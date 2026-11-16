// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.LayoutBlock
import app.openscanner.engine.ocr.layout.LayoutBox
import kotlin.math.roundToLong

/**
 * A PowerPoint deck from a layout (M5 5.3, FR-CNV-008): one slide per page, and on each slide every block of the page placed where it
 * was on the page.
 *
 * The layout boxes are page fractions, so a block's position on its slide is its fraction of the slide's width and height. Text is one
 * text box per block with one paragraph for the block's sentences, in the size its lines were set at. A table is a table, a figure is a picture from the
 * page render, and headers and footers are left out. The slide width is fixed at 16:9 and its height follows the first page's
 * shape; a page of another shape is stretched to it, which keeps every block in its place relative to the page.
 *
 * The package is the smallest one PowerPoint opens: a presentation part, one slide master with one blank layout, a theme, and one
 * slide part per page. Its parts are well-formed XML and its relationships are wired; it has not been opened in PowerPoint on a host.
 */
object PptxWriter {
    /** A 16:9 slide, in EMU: 13.333 inches wide. */
    private const val SLIDE_WIDTH = 12192000L
    private const val EMU_PER_PT = 12700f
    private const val MIN_SLIDE_RATIO = 0.5f
    private const val MAX_SLIDE_RATIO = 2f
    private const val MIN_FONT_PT = 8f
    private const val MAX_FONT_PT = 60f
    private const val FONT_SIZE_OF_LINE = 0.75f
    private const val MIN_TABLE_FONT_PT = 8f
    private const val MAX_TABLE_FONT_PT = 14f
    private val LINE_BREAKS = Regex("[\\r\\n]+")

    fun write(document: OfficeDocument): ByteArray {
        val first = document.pages.first()
        val ratio = (first.heightPt / first.widthPt).coerceIn(MIN_SLIDE_RATIO, MAX_SLIDE_RATIO)
        val slideWidth = SLIDE_WIDTH
        val slideHeight = (SLIDE_WIDTH * ratio).roundToLong()
        val media = ArrayList<OfficePicture>()
        val lang = OfficeLanguage.wordTag(document.language)
        val slides = document.pages.map { page -> slide(page, slideWidth, slideHeight, media, lang) }

        val entries = ArrayList<OfficeZip.Entry>()
        entries += OfficeZip.utf8("[Content_Types].xml", contentTypes(slides.size, media.size))
        entries += OfficeZip.utf8("_rels/.rels", ROOT_RELATIONSHIPS)
        entries += OfficeZip.utf8("docProps/core.xml", coreProperties(document))
        entries += OfficeZip.utf8("docProps/app.xml", APP_PROPERTIES)
        entries += OfficeZip.utf8("ppt/presentation.xml", presentation(slides.size, slideWidth, slideHeight))
        entries += OfficeZip.utf8("ppt/_rels/presentation.xml.rels", presentationRelationships(slides.size))
        entries += OfficeZip.utf8("ppt/presProps.xml", PRES_PROPS)
        entries += OfficeZip.utf8("ppt/viewProps.xml", VIEW_PROPS)
        entries += OfficeZip.utf8("ppt/tableStyles.xml", TABLE_STYLES)
        entries += OfficeZip.utf8("ppt/slideMasters/slideMaster1.xml", SLIDE_MASTER)
        entries += OfficeZip.utf8("ppt/slideMasters/_rels/slideMaster1.xml.rels", SLIDE_MASTER_RELATIONSHIPS)
        entries += OfficeZip.utf8("ppt/slideLayouts/slideLayout1.xml", SLIDE_LAYOUT)
        entries += OfficeZip.utf8("ppt/slideLayouts/_rels/slideLayout1.xml.rels", SLIDE_LAYOUT_RELATIONSHIPS)
        entries += OfficeZip.utf8("ppt/theme/theme1.xml", theme(document.language))
        slides.forEachIndexed { i, slide ->
            entries += OfficeZip.utf8("ppt/slides/slide${i + 1}.xml", slide.xml)
            entries += OfficeZip.utf8("ppt/slides/_rels/slide${i + 1}.xml.rels", slide.relationships)
        }
        media.forEachIndexed { i, picture ->
            entries += OfficeZip.Entry("ppt/media/image${i + 1}.${picture.extension}", picture.png)
        }
        return OfficeZip.write(entries)
    }

    /** A slide's part, and the relationships its part needs: the layout and each picture it shows. */
    private class Slide(val xml: String, val relationships: String)

    private fun slide(page: OfficePage, slideWidth: Long, slideHeight: Long, media: MutableList<OfficePicture>, lang: String): Slide {
        val shapes = StringBuilder()
        val pictureRelations = ArrayList<Pair<String, Int>>()
        var nextId = FIRST_SHAPE_ID
        for ((blockIndex, block) in page.contentBlocks) {
            when (block.kind) {
                BlockKind.TABLE -> {
                    if (block.rows.isNotEmpty()) {
                        shapes.append(table(nextId++, block, slideWidth, slideHeight, lang))
                    }
                }

                BlockKind.FIGURE -> {
                    val picture = page.pictures[blockIndex]
                    if (picture != null) {
                        media += picture
                        val rId = "rId${FIRST_PICTURE_RELATION + pictureRelations.size}"
                        pictureRelations += rId to media.size
                        shapes.append(picture(nextId++, block, picture, rId, slideWidth, slideHeight))
                    } else if (block.lines.isNotEmpty()) {
                        shapes.append(textBox(nextId++, block, slideWidth, slideHeight, lang))
                    }
                }

                BlockKind.HEADER, BlockKind.FOOTER -> {
                    Unit
                }

                else -> {
                    if (block.lines.isNotEmpty()) shapes.append(textBox(nextId++, block, slideWidth, slideHeight, lang))
                }
            }
        }
        val xml = Xml.DECLARATION +
            "<p:sld $NAMESPACES><p:cSld><p:spTree>" + GROUP_HEADER + shapes + "</p:spTree></p:cSld>" +
            "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"
        val rels = StringBuilder(Xml.DECLARATION)
        rels.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        rels.append("<Relationship Id=\"rId1\" Type=\"$REL_BASE/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>")
        for ((rId, mediaNumber) in pictureRelations) {
            val extension = media[mediaNumber - 1].extension
            rels.append("<Relationship Id=\"$rId\" Type=\"$REL_BASE/image\" Target=\"../media/image$mediaNumber.$extension\"/>")
        }
        rels.append("</Relationships>")
        return Slide(xml, rels.toString())
    }

    /**
     * A block of text as one text box holding one paragraph: the lines of the block are joined into a sentence, so a sentence that the
     * page broke across lines is one paragraph, and a word split at a line end is made whole (A5b-021). The runs keep each line's bold
     * and the list markers, which a slide does not draw for the list.
     */
    private fun textBox(id: Int, block: LayoutBlock, slideWidth: Long, slideHeight: Long, lang: String): String {
        val bounds = boundsOf(block.lines.map { LayoutBox(it.left, it.top, it.right, it.bottom) })
        val frame = placeOf(bounds, slideWidth, slideHeight)
        val heights = block.lines.map { it.height }.sorted()
        val medianHeight = heights[heights.size / 2]
        val slideHeightPt = slideHeight / EMU_PER_PT
        val sizePt = (medianHeight * slideHeightPt * FONT_SIZE_OF_LINE).coerceIn(MIN_FONT_PT, MAX_FONT_PT)
        val size = (sizePt * 100).toInt()
        val paragraph = StringBuilder("<a:p>").append(paragraphProperties(OfficeText.plainText(block)))
        for (run in OfficeText.runs(block, keepMarker = true)) {
            val bold = if (run.bold && run.text.isNotBlank()) " b=\"1\"" else ""
            val text = run.text.replace(LINE_BREAKS, " ")
            paragraph.append("<a:r><a:rPr lang=\"").append(Xml.text(lang)).append("\" sz=\"$size\"$bold dirty=\"0\"/>")
                .append("<a:t>").append(Xml.text(text)).append("</a:t></a:r>")
        }
        paragraph.append("</a:p>")
        return "<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"Text $id\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>" +
            "<p:spPr>" + xfrm(frame) + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>" +
            "<p:txBody><a:bodyPr wrap=\"square\" lIns=\"0\" tIns=\"0\" rIns=\"0\" bIns=\"0\" anchor=\"t\"><a:noAutofit/></a:bodyPr>" +
            "<a:lstStyle/>" + paragraph + "</p:txBody></p:sp>"
    }

    private fun table(id: Int, block: LayoutBlock, slideWidth: Long, slideHeight: Long, lang: String): String {
        val rows = block.rows
        val columns = rows.maxOf { it.size }.coerceAtLeast(1)
        val frame = placeOf(boundsOf(block.lines.map { LayoutBox(it.left, it.top, it.right, it.bottom) }), slideWidth, slideHeight)
        val columnWidth = (frame.cx / columns).coerceAtLeast(1L)
        val rowHeight = (frame.cy / rows.size).coerceAtLeast(1L)
        val slideHeightPt = slideHeight / EMU_PER_PT
        val heights = block.lines.map { it.height }.sorted()
        val sizePt = (heights[heights.size / 2] * slideHeightPt * FONT_SIZE_OF_LINE)
            .coerceIn(MIN_TABLE_FONT_PT, MAX_TABLE_FONT_PT)
        val size = (sizePt * 100).toInt()
        val out = StringBuilder()
        out.append("<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id=\"$id\" name=\"Table $id\"/>")
            .append("<p:cNvGraphicFramePr><a:graphicFrameLocks noGrp=\"1\"/></p:cNvGraphicFramePr><p:nvPr/></p:nvGraphicFramePr>")
            .append("<p:xfrm><a:off x=\"${frame.x}\" y=\"${frame.y}\"/><a:ext cx=\"${frame.cx}\" cy=\"${frame.cy}\"/></p:xfrm>")
            .append("<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/table\">")
            .append("<a:tbl><a:tblPr firstRow=\"1\" bandRow=\"1\"/><a:tblGrid>")
        repeat(columns) { out.append("<a:gridCol w=\"$columnWidth\"/>") }
        out.append("</a:tblGrid>")
        for (row in rows) {
            out.append("<a:tr h=\"$rowHeight\">")
            for (column in 0 until columns) {
                val cell = OfficeText.singleLine(row.getOrElse(column) { "" })
                out.append("<a:tc><a:txBody><a:bodyPr/><a:lstStyle/>")
                if (cell.isEmpty()) {
                    out.append("<a:p><a:endParaRPr lang=\"").append(Xml.text(lang)).append("\" sz=\"$size\"/></a:p>")
                } else {
                    out.append("<a:p>").append(paragraphProperties(cell))
                        .append("<a:r><a:rPr lang=\"").append(Xml.text(lang)).append("\" sz=\"$size\"/><a:t>")
                        .append(Xml.text(cell)).append("</a:t></a:r></a:p>")
                }
                out.append("</a:txBody><a:tcPr/></a:tc>")
            }
            out.append("</a:tr>")
        }
        out.append("</a:tbl></a:graphicData></a:graphic></p:graphicFrame>")
        return out.toString()
    }

    /**
     * The paragraph properties of a line that reads right to left: right-aligned and marked as right-to-left, as the other writers mark
     * it. Empty for a line that reads left to right.
     */
    private fun paragraphProperties(text: String): String =
        if (OfficeText.isRightToLeft(text)) "<a:pPr algn=\"r\" rtl=\"1\"/>" else ""

    private fun picture(id: Int, block: LayoutBlock, picture: OfficePicture, rId: String, slideWidth: Long, slideHeight: Long): String {
        val box = block.box ?: LayoutBox(0f, 0f, 1f, 1f)
        val slot = placeOf(box, slideWidth, slideHeight)
        // Centred in its box, at the picture's own shape: as wide as the box allows, or as tall.
        val ratio = picture.widthPx.toFloat() / picture.heightPx
        val (w, h) = if (slot.cx.toFloat() / slot.cy >= ratio) {
            (slot.cy * ratio) to slot.cy.toFloat()
        } else {
            slot.cx.toFloat() to (slot.cx / ratio)
        }
        val fitted = Frame(
            x = slot.x + ((slot.cx - w) / 2).toLong(),
            y = slot.y + ((slot.cy - h) / 2).toLong(),
            cx = w.toLong().coerceAtLeast(1L),
            cy = h.toLong().coerceAtLeast(1L),
        )
        return "<p:pic><p:nvPicPr><p:cNvPr id=\"$id\" name=\"Figure $id\"/>" +
            "<p:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>" +
            "<p:blipFill><a:blip r:embed=\"$rId\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>" +
            "<p:spPr>" + xfrm(fitted) + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr></p:pic>"
    }

    /** A rectangle on the slide, in EMU. */
    private class Frame(val x: Long, val y: Long, val cx: Long, val cy: Long)

    private fun placeOf(box: LayoutBox, slideWidth: Long, slideHeight: Long): Frame {
        val x = (box.left * slideWidth).toLong().coerceIn(0L, slideWidth)
        val y = (box.top * slideHeight).toLong().coerceIn(0L, slideHeight)
        val cx = ((box.right - box.left) * slideWidth).toLong().coerceAtLeast(1L)
        val cy = ((box.bottom - box.top) * slideHeight).toLong().coerceAtLeast(1L)
        return Frame(x, y, cx, cy)
    }

    private fun xfrm(frame: Frame): String =
        "<a:xfrm><a:off x=\"${frame.x}\" y=\"${frame.y}\"/><a:ext cx=\"${frame.cx}\" cy=\"${frame.cy}\"/></a:xfrm>"

    /** The smallest box holding every line of a block, in page fractions. */
    private fun boundsOf(boxes: List<LayoutBox>): LayoutBox = LayoutBox(
        left = boxes.minOf { it.left },
        top = boxes.minOf { it.top },
        right = boxes.maxOf { it.right },
        bottom = boxes.maxOf { it.bottom },
    )

    private fun presentation(slideCount: Int, slideWidth: Long, slideHeight: Long): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<p:presentation $NAMESPACES saveSubsetFonts=\"1\">")
        out.append("<p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>")
        out.append("<p:sldIdLst>")
        for (i in 0 until slideCount) {
            out.append("<p:sldId id=\"${256 + i}\" r:id=\"rId${FIRST_SLIDE_RELATION + i}\"/>")
        }
        out.append("</p:sldIdLst>")
        out.append("<p:sldSz cx=\"$slideWidth\" cy=\"$slideHeight\"/>")
        out.append("<p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>")
        return out.toString()
    }

    private fun presentationRelationships(slideCount: Int): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        out.append("<Relationship Id=\"rId1\" Type=\"$REL_BASE/slideMaster\" Target=\"slideMasters/slideMaster1.xml\"/>")
        out.append("<Relationship Id=\"rId2\" Type=\"$REL_BASE/presProps\" Target=\"presProps.xml\"/>")
        out.append("<Relationship Id=\"rId3\" Type=\"$REL_BASE/viewProps\" Target=\"viewProps.xml\"/>")
        out.append("<Relationship Id=\"rId4\" Type=\"$REL_BASE/tableStyles\" Target=\"tableStyles.xml\"/>")
        for (i in 0 until slideCount) {
            out.append("<Relationship Id=\"rId${FIRST_SLIDE_RELATION + i}\" Type=\"$REL_BASE/slide\" Target=\"slides/slide${i + 1}.xml\"/>")
        }
        out.append("</Relationships>")
        return out.toString()
    }

    private fun contentTypes(slideCount: Int, pictureCount: Int): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">")
        out.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
        out.append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
        out.append("<Default Extension=\"png\" ContentType=\"image/png\"/>")
        out.append("<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>")
        out.append("<Override PartName=\"/ppt/presentation.xml\" ContentType=\"$PML.presentation.main+xml\"/>")
        out.append("<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\"$PML.slideMaster+xml\"/>")
        out.append("<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\"$PML.slideLayout+xml\"/>")
        out.append("<Override PartName=\"/ppt/theme/theme1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.theme+xml\"/>")
        out.append("<Override PartName=\"/ppt/presProps.xml\" ContentType=\"$PML.presProps+xml\"/>")
        out.append("<Override PartName=\"/ppt/viewProps.xml\" ContentType=\"$PML.viewProps+xml\"/>")
        out.append("<Override PartName=\"/ppt/tableStyles.xml\" ContentType=\"$PML.tableStyles+xml\"/>")
        for (i in 1..slideCount) {
            out.append("<Override PartName=\"/ppt/slides/slide$i.xml\" ContentType=\"$PML.slide+xml\"/>")
        }
        out.append("<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>")
        out.append(
            "<Override PartName=\"/docProps/app.xml\" " +
                "ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>",
        )
        out.append("</Types>")
        return out.toString()
    }

    private fun coreProperties(document: OfficeDocument): String {
        val out = StringBuilder(Xml.DECLARATION)
        out.append("<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\"")
        out.append(" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\"")
        out.append(" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">")
        out.append("<dc:title>").append(Xml.text(document.title)).append("</dc:title>")
        out.append("<dc:creator>OpenScanner</dc:creator>")
        out.append("<dcterms:created xsi:type=\"dcterms:W3CDTF\">").append(Xml.text(document.created)).append("</dcterms:created>")
        out.append("<dcterms:modified xsi:type=\"dcterms:W3CDTF\">").append(Xml.text(document.created)).append("</dcterms:modified>")
        out.append("</cp:coreProperties>")
        return out.toString()
    }

    private const val FIRST_SHAPE_ID = 2
    private const val FIRST_PICTURE_RELATION = 2
    private const val FIRST_SLIDE_RELATION = 5
    private const val REL_BASE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PML = "application/vnd.openxmlformats-officedocument.presentationml"

    private const val NAMESPACES = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""

    private const val GROUP_HEADER = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>" +
        "<p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"

    private const val ROOT_RELATIONSHIPS = Xml.DECLARATION +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_BASE/officeDocument\" Target=\"ppt/presentation.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" " +
        "Target=\"docProps/core.xml\"/>" +
        "<Relationship Id=\"rId3\" Type=\"$REL_BASE/extended-properties\" Target=\"docProps/app.xml\"/>" +
        "</Relationships>"

    private const val APP_PROPERTIES = Xml.DECLARATION +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
        "<Application>OpenScanner</Application></Properties>"

    private const val PRES_PROPS = Xml.DECLARATION +
        "<p:presentationPr xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\"/>"

    private const val VIEW_PROPS = Xml.DECLARATION +
        "<p:viewPr xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
        "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
        "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\"/>"

    private const val TABLE_STYLES = Xml.DECLARATION +
        "<a:tblStyleLst xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" def=\"{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}\"/>"

    private const val SLIDE_MASTER = Xml.DECLARATION +
        "<p:sldMaster $NAMESPACES><p:cSld><p:bg><p:bgRef idx=\"1001\"><a:schemeClr val=\"bg1\"/></p:bgRef></p:bg>" +
        "<p:spTree>" + GROUP_HEADER + "</p:spTree></p:cSld>" +
        "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" " +
        "accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
        "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>"

    private const val SLIDE_MASTER_RELATIONSHIPS = Xml.DECLARATION +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_BASE/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"$REL_BASE/theme\" Target=\"../theme/theme1.xml\"/>" +
        "</Relationships>"

    private const val SLIDE_LAYOUT = Xml.DECLARATION +
        "<p:sldLayout $NAMESPACES type=\"blank\" preserve=\"1\"><p:cSld name=\"Blank\"><p:spTree>" + GROUP_HEADER +
        "</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"

    private const val SLIDE_LAYOUT_RELATIONSHIPS = Xml.DECLARATION +
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
        "<Relationship Id=\"rId1\" Type=\"$REL_BASE/slideMaster\" Target=\"../slideMasters/slideMaster1.xml\"/>" +
        "</Relationships>"

    /**
     * The theme's font scheme: Calibri for the Latin script, and the complex-script and East Asian fonts the document's language needs
     * (A5b-020). Where the language needs none, the slot is empty, as it was before.
     */
    private fun fontScheme(language: String): String {
        val fonts = OfficeLanguage.fontsFor(language)
        val scheme = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"" + Xml.text(fonts.eastAsia.orEmpty()) + "\"/>" +
            "<a:cs typeface=\"" + Xml.text(fonts.complex.orEmpty()) + "\"/>"
        return "<a:fontScheme name=\"OpenScanner\"><a:majorFont>$scheme</a:majorFont><a:minorFont>$scheme</a:minorFont></a:fontScheme>"
    }

    /** The theme part: the colours, the font scheme for [language], and the effects. */
    private fun theme(language: String): String = Xml.DECLARATION +
        "<a:theme xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" name=\"OpenScanner\"><a:themeElements>" +
        "<a:clrScheme name=\"OpenScanner\">" +
        "<a:dk1><a:sysClr val=\"windowText\" lastClr=\"000000\"/></a:dk1><a:lt1><a:sysClr val=\"window\" lastClr=\"FFFFFF\"/></a:lt1>" +
        "<a:dk2><a:srgbClr val=\"1F2A36\"/></a:dk2><a:lt2><a:srgbClr val=\"F4F1EA\"/></a:lt2>" +
        "<a:accent1><a:srgbClr val=\"2F6F73\"/></a:accent1><a:accent2><a:srgbClr val=\"B5652B\"/></a:accent2>" +
        "<a:accent3><a:srgbClr val=\"6B7F4E\"/></a:accent3><a:accent4><a:srgbClr val=\"8A6FA8\"/></a:accent4>" +
        "<a:accent5><a:srgbClr val=\"3F6C9E\"/></a:accent5><a:accent6><a:srgbClr val=\"9C4A5A\"/></a:accent6>" +
        "<a:hlink><a:srgbClr val=\"2F6F73\"/></a:hlink><a:folHlink><a:srgbClr val=\"6B5B8A\"/></a:folHlink></a:clrScheme>" +
        fontScheme(language) +
        "<a:fmtScheme name=\"OpenScanner\"><a:fillStyleLst>" +
        "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>" +
        "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:fillStyleLst>" +
        "<a:lnStyleLst><a:ln w=\"6350\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln>" +
        "<a:ln w=\"12700\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln>" +
        "<a:ln w=\"19050\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln></a:lnStyleLst>" +
        "<a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle>" +
        "<a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>" +
        "<a:bgFillStyleLst><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>" +
        "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:bgFillStyleLst></a:fmtScheme>" +
        "</a:themeElements></a:theme>"
}
