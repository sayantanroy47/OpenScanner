// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import java.security.MessageDigest

/**
 * A reflowable EPUB 3 book from a layout (M5 5.3, FR-CNV-010).
 *
 * The package is an OCF container: a stored `mimetype` entry first, `META-INF/container.xml`, and the publication under `OEBPS/`:
 * - `content.opf`, the package document, with a manifest of every part and a spine that lists the chapters in reading order;
 * - `nav.xhtml`, the navigation document, a table of contents built from the headings and nested by their levels;
 * - `text/chapter-N.xhtml`, one chapter per top-level heading. Text before the first top-level heading is a chapter of its own. A
 *   document with no headings is one chapter per page;
 * - the figures' pictures as PNG files under `images/`, and `style.css`.
 *
 * The text reflows, so the columns of the source are not kept (their reading order is); a reader sets the size and the page.
 * Headers and footers are not written. The identifier is a digest of the title, the date and the text, so the same document gives the
 * same book.
 */
object EpubWriter {
    private const val OEBPS = "OEBPS/"
    private const val MIMETYPE = "application/epub+zip"
    private const val STYLE = "body{font-family:serif;line-height:1.5;margin:1em;}" +
        "h1{font-size:1.6em;margin:1em 0 .5em;}h2{font-size:1.35em;margin:1em 0 .4em;}h3{font-size:1.15em;margin:1em 0 .3em;}" +
        "p{margin:.6em 0;text-align:left;}table{border-collapse:collapse;margin:1em 0;}" +
        "td{border:1px solid #888;padding:.2em .4em;vertical-align:top;}img{max-width:100%;height:auto;}"

    /** One block on a chapter's page, with the picture it shows when it is a figure that has one. */
    private class Item(val block: LayoutBlock, val pageNumber: Int, val blockNumber: Int, val picture: OfficePicture?)

    /** A chapter: its file's number, its title, its top level and the items it holds. */
    private class Chapter(val number: Int, val title: String, val level: Int, val anchored: Boolean) {
        val items = ArrayList<Item>()
        val file: String get() = "text/chapter-$number.xhtml"
    }

    /** One entry of the table of contents: its depth, its title and where it links. */
    private class NavEntry(val level: Int, val title: String, val href: String)

    fun write(document: OfficeDocument): ByteArray {
        val language = if (document.language.isBlank()) OfficeDocument.UNDETERMINED_LANGUAGE else document.language
        val modified = utcSeconds(document.created)
        val chapters = chapters(document)
        val pictures = LinkedHashMap<String, OfficePicture>()
        val nav = ArrayList<NavEntry>()
        var headingId = 0
        val headingIds = HashMap<Item, String>()
        for (chapter in chapters) {
            if (!chapter.anchored) nav += NavEntry(chapter.level, chapter.title, chapter.file)
            for (item in chapter.items) {
                item.picture?.let { pictures[OfficeText.pictureName(item.pageNumber, item.blockNumber, extension = it.extension)] = it }
                if (item.block.kind == BlockKind.HEADING) {
                    headingId++
                    val id = "h$headingId"
                    headingIds[item] = id
                    nav += NavEntry(OfficeText.headingLevel(item.block.level), OfficeText.plainText(item.block), chapter.file + "#" + id)
                }
            }
        }

        val chapterFiles = chapters.map { chapter ->
            OfficeZip.utf8(OEBPS + chapter.file, chapterXhtml(chapter, document, language, headingIds))
        }
        val identifier = identifierOf(document)
        val entries = ArrayList<OfficeZip.Entry>()
        entries += OfficeZip.Entry("mimetype", MIMETYPE.toByteArray(Charsets.US_ASCII), stored = true)
        entries += OfficeZip.utf8("META-INF/container.xml", CONTAINER)
        entries += OfficeZip.utf8(OEBPS + "content.opf", packageDocument(document, chapters, pictures, identifier, language, modified))
        entries += OfficeZip.utf8(OEBPS + "nav.xhtml", navigation(nav, language))
        entries += OfficeZip.utf8(OEBPS + "style.css", STYLE)
        entries += chapterFiles
        pictures.forEach { (name, picture) -> entries += OfficeZip.Entry(OEBPS + "images/$name", picture.png) }
        return OfficeZip.write(entries)
    }

    /**
     * The chapters: a new one at each heading of the top level, the level the document's headings start at. A document with no
     * headings is one chapter per page.
     */
    private fun chapters(document: OfficeDocument): List<Chapter> {
        val topLevel = document.pages.flatMap { page ->
            page.contentBlocks.map { it.second }.filter { it.kind == BlockKind.HEADING }
        }.minOfOrNull { OfficeText.headingLevel(it.level) }

        val chapters = ArrayList<Chapter>()
        if (topLevel == null) {
            document.pages.forEach { page ->
                val chapter = Chapter(chapters.size + 1, "${document.title} ${page.index + 1}".trim(), 1, anchored = false)
                page.contentBlocks.forEach { (blockIndex, block) ->
                    chapter.items += Item(block, page.index + 1, blockIndex + 1, page.pictures[blockIndex])
                }
                chapters += chapter
            }
            return chapters
        }
        var current: Chapter? = null
        document.pages.forEach { page ->
            page.contentBlocks.forEach { (blockIndex, block) ->
                val item = Item(block, page.index + 1, blockIndex + 1, page.pictures[blockIndex])
                val startsChapter = block.kind == BlockKind.HEADING && OfficeText.headingLevel(block.level) == topLevel
                if (startsChapter) {
                    current = Chapter(chapters.size + 1, OfficeText.plainText(block), topLevel, anchored = true)
                    chapters += current!!
                } else if (current == null) {
                    current = Chapter(chapters.size + 1, document.title, topLevel, anchored = false)
                    chapters += current!!
                }
                current!!.items += item
            }
        }
        return chapters
    }

    private fun chapterXhtml(chapter: Chapter, document: OfficeDocument, language: String, headingIds: Map<Item, String>): String {
        val out = StringBuilder()
        out.append(Xml.DECLARATION_XHTML)
        out.append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"")
        out.append(langAttributes(language)).append(">\n<head><meta charset=\"utf-8\"/>")
        out.append("<title>").append(Xml.text(chapter.title)).append("</title>")
        out.append("<link rel=\"stylesheet\" type=\"text/css\" href=\"../style.css\"/></head>\n")
        out.append("<body><section epub:type=\"chapter\" id=\"chapter-").append(chapter.number).append("\">\n")
        val items = chapter.items
        var index = 0
        while (index < items.size) {
            val item = items[index]
            val block = item.block
            when (block.kind) {
                BlockKind.HEADING -> {
                    val level = OfficeText.headingLevel(block.level)
                    val id = headingIds[item] ?: ""
                    out.append("<h$level id=\"").append(id).append("\"").append(HtmlWriter.direction(block)).append(">")
                        .append(HtmlWriter.inline(block)).append("</h$level>\n")
                    index++
                }

                BlockKind.PARAGRAPH -> {
                    out.append("<p${HtmlWriter.direction(block)}>").append(HtmlWriter.inline(block)).append("</p>\n")
                    index++
                }

                BlockKind.LIST_ITEM -> {
                    var end = index
                    while (end < items.size && items[end].block.kind == BlockKind.LIST_ITEM) end++
                    HtmlWriter.renderList(items.subList(index, end).map { it.block }, out)
                    index = end
                }

                BlockKind.TABLE -> {
                    HtmlWriter.renderTable(block.rows, out)
                    index++
                }

                BlockKind.FIGURE -> {
                    val picture = item.picture
                    if (picture != null) {
                        val name = OfficeText.pictureName(item.pageNumber, item.blockNumber, extension = picture.extension)
                        val alt = OfficeText.plainText(block).ifEmpty { "Figure" }
                        out.append("<figure><img src=\"../images/").append(name).append("\" alt=\"")
                            .append(Xml.text(alt)).append("\"/></figure>\n")
                    } else if (block.lines.isNotEmpty()) {
                        out.append("<p${HtmlWriter.direction(block)}>").append(HtmlWriter.inline(block)).append("</p>\n")
                    }
                    index++
                }

                BlockKind.HEADER, BlockKind.FOOTER -> {
                    index++
                }
            }
        }
        out.append("</section></body>\n</html>\n")
        return out.toString()
    }

    private fun packageDocument(
        document: OfficeDocument,
        chapters: List<Chapter>,
        pictures: Map<String, OfficePicture>,
        identifier: String,
        language: String,
        modified: String,
    ): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"book-id\"")
        out.append(langAttributes(language)).append(">\n")
        out.append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        out.append("<dc:identifier id=\"book-id\">").append(Xml.text(identifier)).append("</dc:identifier>\n")
        out.append("<dc:title>").append(Xml.text(document.title)).append("</dc:title>\n")
        out.append("<dc:language>").append(Xml.text(language)).append("</dc:language>\n")
        out.append("<meta property=\"dcterms:modified\">").append(Xml.text(modified)).append("</meta>\n")
        out.append("</metadata>\n<manifest>\n")
        out.append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
        out.append("<item id=\"style\" href=\"style.css\" media-type=\"text/css\"/>\n")
        for (chapter in chapters) {
            out.append("<item id=\"chapter-").append(chapter.number).append("\" href=\"").append(chapter.file)
                .append("\" media-type=\"application/xhtml+xml\"/>\n")
        }
        pictures.entries.forEachIndexed { i, (name, picture) ->
            out.append("<item id=\"image-").append(i + 1).append("\" href=\"images/").append(name)
                .append("\" media-type=\"").append(picture.mimeType).append("\"/>\n")
        }
        out.append("</manifest>\n<spine>\n")
        for (chapter in chapters) out.append("<itemref idref=\"chapter-").append(chapter.number).append("\"/>\n")
        out.append("</spine>\n</package>\n")
        return out.toString()
    }

    /** The table of contents: the entries nested by level, each linking to its chapter or heading. */
    private fun navigation(entries: List<NavEntry>, language: String): String {
        val out = StringBuilder(Xml.DECLARATION_XHTML)
        out.append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"")
        out.append(langAttributes(language)).append(">\n<head><meta charset=\"utf-8\"/><title>Contents</title></head>\n")
        out.append("<body><nav epub:type=\"toc\" id=\"toc\"><h1>Contents</h1>\n")
        HtmlWriter.nestItems(
            items = entries,
            level = { it.level },
            ordered = { true },
            content = { "<a href=\"" + Xml.text(it.href) + "\">" + Xml.text(OfficeText.singleLine(it.title)) + "</a>" },
            out = out,
        )
        out.append("</nav></body>\n</html>\n")
        return out.toString()
    }

    private fun langAttributes(language: String): String =
        " xml:lang=\"" + Xml.text(language) + "\""

    /** A stable identifier: the digest of the title, the date and the text of every page. */
    private fun identifierOf(document: OfficeDocument): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(document.title.toByteArray(Charsets.UTF_8))
        digest.update(document.created.toByteArray(Charsets.UTF_8))
        for (page in document.pages) {
            for (block in page.layout.blocks) digest.update(block.text.toByteArray(Charsets.UTF_8))
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return "urn:openscanner:" + hex.take(IDENTIFIER_DIGITS)
    }

    private const val IDENTIFIER_DIGITS = 32

    /**
     * [created] as EPUB 3 requires `dcterms:modified`: UTC, to the second, `CCYY-MM-DDThh:mm:ssZ`. A time with an offset
     * (`2026-10-18T01:30:00+05:30`) is turned to UTC; a value that is not a time is kept with only its fraction of a second dropped.
     */
    internal fun utcSeconds(created: String): String = runCatching {
        java.time.OffsetDateTime.parse(created).toInstant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()
    }.getOrElse { created.replace(Regex("\\.\\d+"), "") }

    private const val CONTAINER = Xml.DECLARATION +
        "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">" +
        "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"
}
