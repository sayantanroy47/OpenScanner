// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock

/**
 * A Word document from a layout (M5 5.3, FR-CNV-006): OOXML written by hand as zipped XML parts.
 *
 * What the document keeps from the layout:
 * - **Headings** as the built-in Heading 1 to 3 styles, so Word's navigation pane and the document outline work.
 * - **Paragraphs** with their bold runs. The PDF's text layer and the OCR give bold, not italic, so italic runs are not written.
 * - **Lists** through the numbering part: a bullet list and a numbered list, with the nesting the analyser found.
 * - **Tables** as real `w:tbl` grids, one column per widest row, empty cells where a row is short.
 * - **Figures** as pictures in `word/media`, sized from their box on the page and fitted to the text area.
 * - **Pages and columns**: each page is its own section with its own size and column count, so a two-column page stays two columns
 *   and a page break falls where the source had one.
 *
 * Headers and footers are not written: the analyser found them, and they would repeat on every page of the output.
 */
object DocxWriter {
    /** Pages are margined by one inch on every side, as Word's own default is. */
    private const val MARGIN_PT = 72f
    private const val TWIPS_PER_PT = 20
    private const val EMU_PER_PT = 12700L
    private const val FIRST_IMAGE_RELATION = 3
    private const val MAX_COLUMNS = 4

    fun write(document: OfficeDocument): ByteArray {
        val pictures = ArrayList<OfficePicture>()
        var drawingId = 0
        val body = StringBuilder()
        // Each run of numbered items is its own list, which starts at 1: a numbered list that comes after a bullet list, a
        // paragraph or a figure does not carry on the count of the list before it. The first run is the one the numbering part
        // defines; each later run gets a number of its own with its count restarted.
        val numberedLists = ArrayList<Int>()
        var openNumbered: Int? = null
        document.pages.forEachIndexed { pageIndex, page ->
            val textWidth = twips(page.widthPt - 2 * MARGIN_PT)
            for ((blockIndex, block) in page.contentBlocks) {
                val numbered = block.kind == BlockKind.LIST_ITEM && OfficeText.isOrdered(block)
                if (!numbered) openNumbered = null
                val rtl = block.kind != BlockKind.TABLE && OfficeText.isRightToLeft(OfficeText.plainText(block))
                when (block.kind) {
                    BlockKind.HEADING -> {
                        body.append(
                            paragraph("Heading${OfficeText.headingLevel(block.level)}", null, OfficeText.runs(block), rtl),
                        )
                    }

                    BlockKind.PARAGRAPH -> {
                        body.append(paragraph(null, null, OfficeText.runs(block), rtl))
                    }

                    BlockKind.LIST_ITEM -> {
                        val list = if (numbered) {
                            openNumbered ?: (NUMBERED_LIST_ID + numberedLists.size).also {
                                numberedLists += it
                                openNumbered = it
                            }
                        } else {
                            BULLET_LIST_ID
                        }
                        val level = OfficeText.listLevel(block.level)
                        body.append(paragraph("ListParagraph", list to level, OfficeText.runs(block), rtl))
                    }

                    BlockKind.TABLE -> {
                        body.append(table(block.rows, textWidth))
                    }

                    BlockKind.FIGURE -> {
                        val picture = page.pictures[blockIndex]
                        if (picture != null) {
                            pictures += picture
                            drawingId++
                            val rId = "rId${FIRST_IMAGE_RELATION + pictures.size - 1}"
                            val name = "image${pictures.size}.${picture.extension}"
                            body.append(figure(page, block, picture, drawingId, rId, name))
                        } else {
                            // The picture is missing, so the words that sat on it are kept as a paragraph rather than lost.
                            val runs = OfficeText.runs(block)
                            if (runs.isNotEmpty()) body.append(paragraph(null, null, runs, rtl))
                        }
                    }

                    BlockKind.HEADER, BlockKind.FOOTER -> {
                        Unit
                    }
                }
            }
            val section = sectionProperties(page)
            if (pageIndex == document.pages.lastIndex) {
                body.append(section)
            } else {
                body.append("<w:p><w:pPr>").append(section).append("</w:pPr></w:p>")
            }
        }
        val documentXml = Xml.DECLARATION +
            "<w:document $NAMESPACES><w:body>" + body + "</w:body></w:document>"

        val entries = ArrayList<OfficeZip.Entry>()
        entries += OfficeZip.utf8("[Content_Types].xml", contentTypes())
        entries += OfficeZip.utf8("_rels/.rels", ROOT_RELATIONSHIPS)
        entries += OfficeZip.utf8("docProps/core.xml", coreProperties(document))
        entries += OfficeZip.utf8("docProps/app.xml", APP_PROPERTIES)
        entries += OfficeZip.utf8("word/document.xml", documentXml)
        entries += OfficeZip.utf8("word/_rels/document.xml.rels", documentRelationships(pictures))
        entries += OfficeZip.utf8("word/styles.xml", styles(document.language))
        entries += OfficeZip.utf8("word/numbering.xml", numbering(numberedLists.size))
        pictures.forEachIndexed { i, picture ->
            entries += OfficeZip.Entry("word/media/image${i + 1}.${picture.extension}", picture.png)
        }
        return OfficeZip.write(entries)
    }

    /** A paragraph. A right-to-left paragraph is marked as one, so Word aligns it to the right and runs its words the other way. */
    private fun paragraph(style: String?, list: Pair<Int, Int>?, runs: List<TextRun>, rtl: Boolean = false): String {
        val pPr = StringBuilder()
        if (style != null) pPr.append("<w:pStyle w:val=\"").append(style).append("\"/>")
        if (list != null) {
            val (numId, level) = list
            pPr.append("<w:numPr><w:ilvl w:val=\"").append(level).append("\"/>")
                .append("<w:numId w:val=\"").append(numId).append("\"/></w:numPr>")
        }
        if (rtl) pPr.append("<w:bidi/>")
        val properties = if (pPr.isEmpty()) "" else "<w:pPr>$pPr</w:pPr>"
        return "<w:p>" + properties + runs.joinToString("") { runXml(it, rtl) } + "</w:p>"
    }

    private fun runXml(run: TextRun, rtl: Boolean): String {
        val properties = StringBuilder()
        if (run.bold) properties.append("<w:b/>")
        if (rtl) properties.append("<w:rtl/>")
        val rPr = if (properties.isEmpty()) "" else "<w:rPr>$properties</w:rPr>"
        return "<w:r>" + rPr + "<w:t xml:space=\"preserve\">" + Xml.text(run.text) + "</w:t></w:r>"
    }

    private fun table(rows: List<List<String>>, textWidth: Int): String {
        if (rows.isEmpty()) return ""
        val columns = rows.maxOf { it.size }.coerceAtLeast(1)
        val columnWidth = (textWidth / columns).coerceAtLeast(1)
        val out = StringBuilder()
        out.append("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/>")
            .append("<w:tblW w:w=\"").append(columnWidth * columns).append("\" w:type=\"dxa\"/>")
            .append("<w:tblLayout w:type=\"fixed\"/><w:tblLook w:val=\"04A0\"/></w:tblPr>")
        out.append("<w:tblGrid>")
        repeat(columns) { out.append("<w:gridCol w:w=\"").append(columnWidth).append("\"/>") }
        out.append("</w:tblGrid>")
        for (row in rows) {
            out.append("<w:tr>")
            for (column in 0 until columns) {
                val cell = OfficeText.singleLine(row.getOrElse(column) { "" })
                out.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(columnWidth).append("\" w:type=\"dxa\"/></w:tcPr>")
                if (cell.isEmpty()) {
                    out.append("<w:p/>")
                } else {
                    out.append(paragraph(null, null, listOf(TextRun(cell, false)), OfficeText.isRightToLeft(cell)))
                }
                out.append("</w:tc>")
            }
            out.append("</w:tr>")
        }
        out.append("</w:tbl>")
        return out.toString()
    }

    private fun figure(
        page: OfficePage,
        block: LayoutBlock,
        picture: OfficePicture,
        id: Int,
        rId: String,
        name: String,
    ): String {
        val box = block.box
        // A picture on a page of columns is fitted to one column, the space it is set in: fitted to the page's width it ran over the
        // column beside it.
        val columns = page.layout.columns.coerceIn(1, MAX_COLUMNS)
        val maxWidth = ((page.widthPt - 2 * MARGIN_PT - (columns - 1) * COLUMN_GAP_PT) / columns).coerceAtLeast(MIN_TEXT_PT)
        val maxHeight = (page.heightPt - 2 * MARGIN_PT).coerceAtLeast(MIN_TEXT_PT)
        // The figure keeps its size relative to the page it sat on, and is fitted to the text area when it is larger than that.
        val naturalWidth = if (box != null) (box.right - box.left) * page.widthPt else maxWidth
        val naturalHeight = naturalWidth * picture.heightPx / picture.widthPx
        val (widthPt, heightPt) = OfficeText.fit(naturalWidth, naturalHeight, maxWidth, maxHeight)
        val cx = (widthPt * EMU_PER_PT).toLong().coerceAtLeast(1L)
        val cy = (heightPt * EMU_PER_PT).toLong().coerceAtLeast(1L)
        val drawing = "<w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">" +
            "<wp:extent cx=\"$cx\" cy=\"$cy\"/>" +
            "<wp:docPr id=\"$id\" name=\"Figure $id\"/>" +
            "<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>" +
            "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:pic><pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"$name\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip r:embed=\"$rId\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm>" +
            "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic>" +
            "</a:graphicData></a:graphic></wp:inline></w:drawing>"
        return "<w:p><w:r>$drawing</w:r></w:p>"
    }

    /** The section a page is written in: its own size, its column count, and a page margin of one inch. */
    private fun sectionProperties(page: OfficePage): String {
        val columns = page.layout.columns.coerceIn(1, MAX_COLUMNS)
        return "<w:sectPr><w:type w:val=\"nextPage\"/>" +
            "<w:pgSz w:w=\"${twips(page.widthPt)}\" w:h=\"${twips(page.heightPt)}\"/>" +
            "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" " +
            "w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/>" +
            "<w:cols w:num=\"$columns\" w:space=\"720\"/></w:sectPr>"
    }

    private fun twips(points: Float): Int = (points * TWIPS_PER_PT).toInt().coerceAtLeast(1)

    private fun contentTypes(): String = Xml.DECLARATION +
        "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Default Extension=\"png\" ContentType=\"image/png\"/>" +
        "<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>" +
        "<Override PartName=\"/word/document.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
        "<Override PartName=\"/word/styles.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
        "<Override PartName=\"/word/numbering.xml\" " +
        "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml\"/>" +
        "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
        "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>" +
        "</Types>"

    private fun documentRelationships(pictures: List<OfficePicture>): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        out.append("<Relationship Id=\"rId1\" Type=\"$REL_BASE/styles\" Target=\"styles.xml\"/>")
        out.append("<Relationship Id=\"rId2\" Type=\"$REL_BASE/numbering\" Target=\"numbering.xml\"/>")
        pictures.forEachIndexed { i, picture ->
            out.append(
                "<Relationship Id=\"rId${FIRST_IMAGE_RELATION + i}\" Type=\"$REL_BASE/image\" " +
                    "Target=\"media/image${i + 1}.${picture.extension}\"/>",
            )
        }
        out.append("</Relationships>")
        return out.toString()
    }

    private fun coreProperties(document: OfficeDocument): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\"")
        out.append(" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\"")
        out.append(" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">")
        out.append("<dc:title>").append(Xml.text(document.title)).append("</dc:title>")
        if (document.language != OfficeDocument.UNDETERMINED_LANGUAGE) {
            out.append("<dc:language>").append(Xml.text(document.language)).append("</dc:language>")
        }
        out.append("<dc:creator>OpenScanner</dc:creator>")
        out.append("<dcterms:created xsi:type=\"dcterms:W3CDTF\">").append(Xml.text(document.created)).append("</dcterms:created>")
        out.append("<dcterms:modified xsi:type=\"dcterms:W3CDTF\">").append(Xml.text(document.created)).append("</dcterms:modified>")
        out.append("</cp:coreProperties>")
        return out.toString()
    }

    private const val MIN_TEXT_PT = 72f

    /** The space between two columns, in points: the 720 twips [sectionProperties] sets. */
    private const val COLUMN_GAP_PT = 36f

    private const val REL_BASE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    private const val NAMESPACES = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" " +
        "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\""

    private const val ROOT_RELATIONSHIPS = Xml.DECLARATION +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_BASE/officeDocument\" Target=\"word/document.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" " +
        "Target=\"docProps/core.xml\"/>" +
        "<Relationship Id=\"rId3\" Type=\"$REL_BASE/extended-properties\" Target=\"docProps/app.xml\"/>" +
        "</Relationships>"

    private const val APP_PROPERTIES = Xml.DECLARATION +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
        "<Application>OpenScanner</Application></Properties>"

    /**
     * The default run properties of a document in [language]: Calibri for the Latin script, the complex-script and East Asian fonts the
     * language needs (A5b-020), and the language tag Word spell-checks and reads aloud with (A5b-019). The bidi language is the document's
     * own when it reads right to left, else Word's Arabic default, so a right-to-left run is not read with the wrong rules.
     */
    private fun runDefaults(language: String): String {
        val fonts = OfficeLanguage.fontsFor(language)
        val rFonts = StringBuilder("<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:cs=\"")
            .append(Xml.text(fonts.complex ?: "Calibri")).append('"')
        fonts.eastAsia?.let { rFonts.append(" w:eastAsia=\"").append(Xml.text(it)).append('"') }
        rFonts.append("/>")
        val tag = Xml.text(OfficeLanguage.wordTag(language))
        val bidi = if (OfficeLanguage.isRightToLeft(language)) tag else "ar-SA"
        return "<w:rPr>$rFonts<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/><w:lang w:val=\"$tag\" w:bidi=\"$bidi\"/></w:rPr>"
    }

    /** Normal, the three heading levels, list paragraphs, and the table grid. Names are the built-in ones Word recognises. */
    private fun styles(language: String): String = Xml.DECLARATION +
        "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
        "<w:docDefaults><w:rPrDefault>" + runDefaults(language) + "</w:rPrDefault>" +
        "<w:pPrDefault><w:pPr><w:spacing w:after=\"160\" w:line=\"259\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
        "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
        headingStyle(1, 32, 240) +
        headingStyle(2, 28, 200) +
        headingStyle(3, 24, 160) +
        "<w:style w:type=\"paragraph\" w:styleId=\"ListParagraph\"><w:name w:val=\"List Paragraph\"/>" +
        "<w:basedOn w:val=\"Normal\"/><w:qFormat/><w:pPr><w:ind w:left=\"720\"/><w:contextualSpacing/></w:pPr></w:style>" +
        "<w:style w:type=\"table\" w:default=\"1\" w:styleId=\"TableNormal\"><w:name w:val=\"Normal Table\"/>" +
        "<w:uiPriority w:val=\"99\"/><w:semiHidden/><w:tblPr><w:tblInd w:w=\"0\" w:type=\"dxa\"/>" +
        "<w:tblCellMar><w:top w:w=\"0\" w:type=\"dxa\"/><w:left w:w=\"108\" w:type=\"dxa\"/>" +
        "<w:bottom w:w=\"0\" w:type=\"dxa\"/><w:right w:w=\"108\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style>" +
        "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:basedOn w:val=\"TableNormal\"/>" +
        "<w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr><w:tblPr><w:tblBorders>" +
        "<w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/>" +
        "<w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/>" +
        "<w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/>" +
        "<w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/>" +
        "<w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/>" +
        "<w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"auto\"/>" +
        "</w:tblBorders></w:tblPr></w:style>" +
        "</w:styles>"

    private fun headingStyle(level: Int, halfPoints: Int, before: Int): String =
        "<w:style w:type=\"paragraph\" w:styleId=\"Heading$level\"><w:name w:val=\"heading $level\"/>" +
            "<w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:uiPriority w:val=\"9\"/><w:qFormat/>" +
            "<w:pPr><w:keepNext/><w:keepLines/><w:spacing w:before=\"$before\" w:after=\"120\"/>" +
            "<w:outlineLvl w:val=\"${level - 1}\"/></w:pPr>" +
            "<w:rPr><w:b/><w:sz w:val=\"$halfPoints\"/><w:szCs w:val=\"$halfPoints\"/></w:rPr></w:style>"

    /**
     * The numbering part: a bullet list (numId 1), and a decimal list for each run of numbered items, each nine levels deep and indented
     * 360 twips a level. The first decimal list is numId 2; every later one shares its definition but restarts its count at 1.
     */
    private fun numbering(numberedLists: Int): String {
        val nums = StringBuilder()
        nums.append("<w:num w:numId=\"$BULLET_LIST_ID\"><w:abstractNumId w:val=\"0\"/></w:num>")
        for (i in 0 until maxOf(1, numberedLists)) {
            val numId = NUMBERED_LIST_ID + i
            nums.append("<w:num w:numId=\"$numId\"><w:abstractNumId w:val=\"1\"/>")
            if (i > 0) nums.append("<w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride>")
            nums.append("</w:num>")
        }
        return Xml.DECLARATION +
            "<w:numbering xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            bulletAbstract(0) + numberedAbstract(1) + nums +
            "</w:numbering>"
    }

    private const val BULLET_LIST_ID = 1
    private const val NUMBERED_LIST_ID = 2

    private fun bulletAbstract(id: Int): String {
        val levels = (0..OfficeText.MAX_LIST_LEVEL).joinToString("") { level ->
            "<w:lvl w:ilvl=\"$level\"><w:start w:val=\"1\"/><w:numFmt w:val=\"bullet\"/>" +
                "<w:lvlText w:val=\"${if (level % 2 == 0) "•" else "◦"}\"/><w:lvlJc w:val=\"left\"/>" +
                "<w:pPr><w:ind w:left=\"${720 + 360 * level}\" w:hanging=\"360\"/></w:pPr></w:lvl>"
        }
        return "<w:abstractNum w:abstractNumId=\"$id\"><w:multiLevelType w:val=\"hybridMultilevel\"/>$levels</w:abstractNum>"
    }

    private fun numberedAbstract(id: Int): String {
        val levels = (0..OfficeText.MAX_LIST_LEVEL).joinToString("") { level ->
            "<w:lvl w:ilvl=\"$level\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/>" +
                "<w:lvlText w:val=\"%${level + 1}.\"/><w:lvlJc w:val=\"left\"/>" +
                "<w:pPr><w:ind w:left=\"${720 + 360 * level}\" w:hanging=\"360\"/></w:pPr></w:lvl>"
        }
        return "<w:abstractNum w:abstractNumId=\"$id\"><w:multiLevelType w:val=\"hybridMultilevel\"/>$levels</w:abstractNum>"
    }
}
