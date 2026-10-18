// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import app.openscanner.engine.ocr.layout.LayoutBox
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutSegment
import app.openscanner.engine.ocr.layout.PageLayout
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.NodeList
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * A synthetic layout every writer is tested with: no engine, no model, the blocks written out by hand, so each test knows exactly what
 * the writer was given. Page 1 has a running header and footer, a heading, a bold lead-in, two columns, a bullet list, a numbered list
 * nested under it, a table whose last row is short, and a figure with a picture. Page 2 has a top-level heading and a paragraph.
 */
internal object Fixtures {
    const val TITLE = "Quarterly review"
    const val CREATED = "2026-10-17T10:00:00Z"
    const val PAGE_WIDTH = 595f
    const val PAGE_HEIGHT = 842f

    /** A picture of [width] by [height] pixels with a different colour in each pixel, encoded as PNG. */
    fun picture(width: Int, height: Int): OfficePicture {
        val rgba = ByteArray(width * height * 4)
        for (i in 0 until width * height) {
            rgba[i * 4] = (i * 37).toByte()
            rgba[i * 4 + 1] = (i * 91 + 7).toByte()
            rgba[i * 4 + 2] = (i * 13 + 200).toByte()
            rgba[i * 4 + 3] = 0xFF.toByte()
        }
        return OfficePicture(PngEncoder.encodeRgba(width, height, rgba), width, height)
    }

    fun line(
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        bold: Boolean = false,
        segments: List<LayoutSegment>? = null,
    ): LayoutLine = LayoutLine(text, left, top, right, bottom, segments ?: listOf(LayoutSegment(left, right, text)), bold)

    fun block(kind: BlockKind, vararg lines: LayoutLine, level: Int = 0, column: Int = 0, box: LayoutBox? = null): LayoutBlock =
        LayoutBlock(kind, lines.toList(), level, column, box)

    fun document(): OfficeDocument {
        val figureBox = LayoutBox(0.1f, 0.6f, 0.5f, 0.8f)
        val page1Blocks = listOf(
            block(BlockKind.HEADER, line("Company report", 0.1f, 0.02f, 0.5f, 0.04f)),
            block(BlockKind.HEADING, line(TITLE, 0.1f, 0.08f, 0.6f, 0.12f), level = 1),
            block(
                BlockKind.PARAGRAPH,
                line("Lead in.", 0.1f, 0.14f, 0.25f, 0.16f, bold = true),
                line("Regular body text follows.", 0.1f, 0.17f, 0.6f, 0.19f),
            ),
            block(BlockKind.HEADING, line("Findings", 0.1f, 0.22f, 0.4f, 0.25f), level = 2),
            block(BlockKind.PARAGRAPH, line("Left column text.", 0.1f, 0.27f, 0.45f, 0.29f), column = 0),
            block(BlockKind.PARAGRAPH, line("Right column text.", 0.55f, 0.27f, 0.9f, 0.29f), column = 1),
            block(BlockKind.LIST_ITEM, line("• first item", 0.1f, 0.31f, 0.4f, 0.33f)),
            block(BlockKind.LIST_ITEM, line("• second item", 0.1f, 0.34f, 0.4f, 0.36f)),
            block(BlockKind.LIST_ITEM, line("1. step one", 0.14f, 0.37f, 0.4f, 0.39f), level = 1),
            block(BlockKind.LIST_ITEM, line("2. step two", 0.14f, 0.40f, 0.4f, 0.42f), level = 1),
            block(
                BlockKind.TABLE,
                line(
                    "Item Qty Price",
                    0.1f,
                    0.44f,
                    0.6f,
                    0.46f,
                    segments = listOf(
                        LayoutSegment(0.1f, 0.2f, "Item"),
                        LayoutSegment(0.3f, 0.35f, "Qty"),
                        LayoutSegment(0.45f, 0.55f, "Price"),
                    ),
                ),
                line(
                    "Widget 3 9.00",
                    0.1f,
                    0.47f,
                    0.6f,
                    0.49f,
                    segments = listOf(
                        LayoutSegment(0.1f, 0.2f, "Widget"),
                        LayoutSegment(0.3f, 0.35f, "3"),
                        LayoutSegment(0.45f, 0.55f, "9.00"),
                    ),
                ),
                line(
                    "Gadget 1",
                    0.1f,
                    0.50f,
                    0.6f,
                    0.52f,
                    segments = listOf(LayoutSegment(0.1f, 0.2f, "Gadget"), LayoutSegment(0.3f, 0.35f, "1")),
                ),
            ),
            block(BlockKind.FIGURE, line("Chart label", 0.15f, 0.65f, 0.3f, 0.67f), box = figureBox),
            block(BlockKind.FOOTER, line("Page 1", 0.45f, 0.95f, 0.55f, 0.97f)),
        )
        val figureIndex = page1Blocks.indexOfFirst { it.kind == BlockKind.FIGURE }
        val page1 = OfficePage(
            index = 0,
            widthPt = PAGE_WIDTH,
            heightPt = PAGE_HEIGHT,
            layout = PageLayout(pageIndex = 0, blocks = page1Blocks, columns = 2),
            pictures = mapOf(figureIndex to picture(4, 2)),
        )
        val page2 = OfficePage(
            index = 1,
            widthPt = PAGE_WIDTH,
            heightPt = PAGE_HEIGHT,
            layout = PageLayout(
                pageIndex = 1,
                blocks = listOf(
                    block(BlockKind.HEADING, line("Appendix", 0.1f, 0.08f, 0.4f, 0.12f), level = 1),
                    block(BlockKind.PARAGRAPH, line("Appendix text.", 0.1f, 0.14f, 0.5f, 0.16f)),
                ),
                columns = 1,
            ),
        )
        return OfficeDocument(
            title = TITLE,
            pages = listOf(page1, page2),
            created = CREATED,
            language = "en",
            source = "Test scan",
            tags = listOf("finance", "q4"),
        )
    }

    /** Every entry of a ZIP, by name, in the order written. */
    fun unzip(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out[entry.name] = zip.readBytes()
            }
        }
        return out
    }

    /** The entries of a ZIP in the order written, with their stored flag, for the EPUB mimetype rule. */
    fun zipOrder(bytes: ByteArray): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                out += entry.name to entry.method
                zip.readBytes()
            }
        }
        return out
    }

    /** Parses a well-formed XML part, namespace aware. Throws when the text is not well-formed. */
    fun parse(text: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
    }

    fun parse(bytes: ByteArray): Document = parse(String(bytes, Charsets.UTF_8))

    /** Every element with [localName] in [namespace], in document order. */
    fun elements(node: Node, namespace: String, localName: String): List<Element> {
        val list: NodeList = (node as? Document)?.getElementsByTagNameNS(namespace, localName)
            ?: (node as Element).getElementsByTagNameNS(namespace, localName)
        return (0 until list.length).map { list.item(it) as Element }
    }

    /** The direct child elements of [node] (not their descendants), in order. */
    fun children(node: Node): List<Element> {
        val out = ArrayList<Element>()
        var child = node.firstChild
        while (child != null) {
            if (child.nodeType == Node.ELEMENT_NODE) out += child as Element
            child = child.nextSibling
        }
        return out
    }

    /**
     * All text inside [node], concatenated. A document has no text of its own (the DOM gives it none), so its root element's text is
     * taken.
     */
    fun textOf(node: Node): String {
        val root: Node = if (node is Document) node.documentElement else node
        return root.textContent.orEmpty()
    }

    const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    const val R_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    const val A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
    const val P_NS = "http://schemas.openxmlformats.org/presentationml/2006/main"
    const val PKG_REL_NS = "http://schemas.openxmlformats.org/package/2006/relationships"
    const val OPF_NS = "http://www.idpf.org/2007/opf"
    const val XHTML_NS = "http://www.w3.org/1999/xhtml"
    const val EPUB_NS = "http://www.idpf.org/2007/ops"
}
