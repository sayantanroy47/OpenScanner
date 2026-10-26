// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.engine.pdf.viewer.PdfRect
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * The XFDF (XML Forms Data Format) serialiser and parser for annotations (FR-ANN-012). Each annotation is an element named after
 * its PDF subtype (`square`, `highlight`, `freetext` ...) under `annots`, with the attributes XFDF defines: `page`, `rect`,
 * `color`, `name`, `title` (the author), `inreplyto`, `state`, `statemodel`, `coords`, `vertices`, `start`, `end`, `head`, `tail`,
 * and the border's `width`, `style` and `dashes` (a dashed border is `style="dash"` with `dashes="3,2"`).
 *
 * Coordinates are written in PDF user space, so Acrobat places them where the app did; the codec needs the height of each page to
 * convert. The name of an annotation is its object number, and a reply names its parent by that number, which is how XFDF links
 * replies. Reading gives back the numbers the file names; the caller maps them to the document's objects.
 *
 * Not carried: the bytes of a file attachment (a voice comment's audio), since XFDF has no place for them. The annotation's place,
 * its text and its reply come back; the audio stays in the document it came from.
 */
object XfdfCodec {
    private const val NAMESPACE = "http://ns.adobe.com/xfdf/"

    /** The XFDF border style of a dashed border, and the dash array it is drawn with (three points on, two off). */
    private const val DASHED_STYLE = "dash"
    private const val DASH_PATTERN = "3,2"

    /** The XFDF text for [annotations]. Annotations without an object number are named by their position in the list. */
    fun write(annotations: List<PdfAnnotation>, pageHeight: PageHeights): String {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<xfdf xmlns=\"").append(NAMESPACE).append("\" xml:space=\"preserve\">\n")
        out.append("<annots>\n")
        annotations.forEachIndexed { index, annotation ->
            writeAnnotation(out, annotation, index, pageHeight(annotation.page))
        }
        out.append("</annots>\n")
        out.append("</xfdf>\n")
        return out.toString()
    }

    /**
     * The annotations in [xml]. Throws [AnnotationExchangeException] when the text is not XML or has no `annots` element. An element
     * the codec does not know is skipped, so a file from another tool still gives the annotations it has.
     */
    fun read(xml: String, pageHeight: PageHeights): List<PdfAnnotation> {
        val root = parse(xml).documentElement ?: throw AnnotationExchangeException("The XFDF has no root element")
        val annots = childElements(root).firstOrNull { it.nodeName == "annots" }
            ?: throw AnnotationExchangeException("The XFDF has no annots element")
        val out = ArrayList<PdfAnnotation>()
        for (element in childElements(annots)) {
            val kind = ExchangeNames.kindOfSubtype(element.nodeName) ?: continue
            out += readAnnotation(element, kind, pageHeight)
        }
        return out
    }

    private fun writeAnnotation(out: StringBuilder, a: PdfAnnotation, index: Int, height: Float) {
        val tag = ExchangeNames.subtypeName(a.kind).lowercase()
        val attributes = ArrayList<Pair<String, String>>()
        attributes += "page" to a.page.toString()
        attributes += "name" to (if (a.id > 0) a.id.toString() else "new-$index")
        attributes += "rect" to rectText(a.rect, height)
        attributes += "color" to colorHex(a.color)
        attributes += "opacity" to exchangeNumber(a.opacity)
        attributes += "width" to exchangeNumber(a.borderWidth)
        a.fill?.let { attributes += "interior-color" to colorHex(it) }
        if (a.author.isNotEmpty()) attributes += "title" to a.author
        if (a.inReplyTo > 0) attributes += "inreplyto" to a.inReplyTo.toString()
        if (a.status != ReviewStatus.NONE) {
            attributes += "state" to a.status.pdfState
            attributes += "statemodel" to "Review"
        }
        if (a.cloudy) attributes += "cloudy" to "true"
        if (a.dashed && a.kind.hasBorder) {
            attributes += "style" to DASHED_STYLE
            attributes += "dashes" to DASH_PATTERN
        }
        if (a.kind == AnnotationKind.FREE_TEXT) attributes += "fontsize" to exchangeNumber(a.fontSize)
        if (a.callout.isNotEmpty()) attributes += "callout" to pointsText(a.callout, height)
        if (a.stampName.isNotEmpty()) attributes += "icon" to a.stampName
        if (a.linkUri.isNotEmpty()) attributes += "href" to a.linkUri
        if (a.linkPage >= 0) attributes += "dest" to a.linkPage.toString()
        if (a.kind == AnnotationKind.LINE && a.vertices.size >= 2) {
            attributes += "start" to pointText(a.vertices[0], height)
            attributes += "end" to pointText(a.vertices[1], height)
            attributes += "head" to ExchangeNames.lineEndingName(a.lineStart)
            attributes += "tail" to ExchangeNames.lineEndingName(a.lineEnding)
        }
        if (a.quads.isNotEmpty()) attributes += "coords" to quadsText(a, height)
        if (a.vertices.isNotEmpty() && a.kind != AnnotationKind.LINE) {
            attributes += "vertices" to pointsText(a.vertices, height)
        }
        a.attachment?.let {
            attributes += "filename" to it.name
            attributes += "mimetype" to it.mimeType
        }

        out.append('<').append(tag)
        for ((key, value) in attributes) {
            out.append(' ').append(key).append("=\"").append(escapeAttribute(value)).append('"')
        }
        val hasInk = a.kind == AnnotationKind.INK && a.strokes.isNotEmpty()
        val hasContents = a.contents.isNotEmpty()
        if (!hasInk && !hasContents) {
            out.append("/>\n")
            return
        }
        out.append(">\n")
        if (hasContents) {
            out.append("<contents>").append(escapeText(a.contents)).append("</contents>\n")
        }
        if (hasInk) {
            out.append("<inklist>\n")
            for (stroke in a.strokes) {
                out.append("<gesture>").append(pointsText(stroke, height)).append("</gesture>\n")
            }
            out.append("</inklist>\n")
        }
        out.append("</").append(tag).append(">\n")
    }

    private fun readAnnotation(element: Element, kind: AnnotationKind, pageHeights: PageHeights): PdfAnnotation {
        val page = element.getAttribute("page").toIntOrNull()?.coerceAtLeast(0) ?: 0
        val height = pageHeights(page)
        val rawRect = numbersOf(element.getAttribute("rect"))
        val rect = if (rawRect.size == 4) {
            PdfRect(rawRect[0], height - rawRect[3], rawRect[2], height - rawRect[1])
        } else {
            PdfRect(0f, 0f, 0f, 0f)
        }
        val quads = quadsOf(numbersOf(element.getAttribute("coords")), height)
        val strokes = readStrokes(element, height)
        val lineVertices = if (kind == AnnotationKind.LINE) {
            listOfNotNull(pointOf(element.getAttribute("start"), height), pointOf(element.getAttribute("end"), height))
        } else {
            emptyList()
        }
        val vertices = if (kind == AnnotationKind.LINE) lineVertices else pointsOf(element.getAttribute("vertices"), height)
        val callout = pointsOf(element.getAttribute("callout"), height).takeIf { it.size in 2..3 } ?: emptyList()
        val contents = (childElements(element).firstOrNull { it.nodeName == "contents" }?.textContent).orEmpty()
        val dest = element.getAttribute("dest").toIntOrNull()?.takeIf { it >= 0 } ?: -1
        val boundsRect = if (rawRect.size == 4) rect else boundsOf(
            quads.flatMap { listOf(it.upperLeft, it.upperRight, it.lowerLeft, it.lowerRight) } + strokes.flatten() + vertices,
        )
        return PdfAnnotation(
            id = element.getAttribute("name").toIntOrNull()?.takeIf { it > 0 } ?: 0,
            page = page,
            kind = kind,
            rect = boundsRect,
            color = colorFromHex(element.getAttribute("color")) ?: PdfColor.BLACK,
            opacity = unitOr(element.getAttribute("opacity").toFloatOrNull(), 1f),
            borderWidth = nonNegativeOr(element.getAttribute("width").toFloatOrNull(), PdfAnnotation.DEFAULT_BORDER_WIDTH),
            fill = colorFromHex(element.getAttribute("interior-color").takeIf { it.isNotEmpty() }),
            contents = contents,
            quads = quads,
            strokes = strokes,
            vertices = vertices,
            lineStart = ExchangeNames.lineEndingOf(element.getAttribute("head").takeIf { it.isNotEmpty() }),
            lineEnding = ExchangeNames.lineEndingOf(element.getAttribute("tail").takeIf { it.isNotEmpty() }),
            fontSize = nonNegativeOr(element.getAttribute("fontsize").toFloatOrNull(), PdfAnnotation.DEFAULT_FONT_SIZE),
            cloudy = element.getAttribute("cloudy") == "true",
            dashed = kind.hasBorder && element.getAttribute("style") == DASHED_STYLE,
            callout = callout,
            author = element.getAttribute("title"),
            inReplyTo = element.getAttribute("inreplyto").toIntOrNull()?.takeIf { it > 0 } ?: 0,
            status = if (element.getAttribute("statemodel") == "Review" || element.getAttribute("state").isNotEmpty()) {
                ReviewStatus.fromPdfState(element.getAttribute("state"))
            } else {
                ReviewStatus.NONE
            },
            linkUri = element.getAttribute("href"),
            linkPage = dest,
            stampName = element.getAttribute("icon"),
        )
    }

    private fun readStrokes(element: Element, height: Float): List<List<PdfPoint>> {
        val inklist = childElements(element).firstOrNull { it.nodeName == "inklist" } ?: return emptyList()
        return childElements(inklist)
            .filter { it.nodeName == "gesture" }
            .map { pointsOf(it.textContent, height) }
            .filter { it.isNotEmpty() }
    }

    private fun quadsOf(numbers: List<Float>, height: Float): List<PdfQuad> = numbers.chunked(8)
        .filter { it.size == 8 }
        .map { n ->
            PdfQuad(
                upperLeft = fromPdfSpace(n[0], n[1], height),
                upperRight = fromPdfSpace(n[2], n[3], height),
                lowerLeft = fromPdfSpace(n[4], n[5], height),
                lowerRight = fromPdfSpace(n[6], n[7], height),
            )
        }

    /** Points written as `x,y;x,y;...`. A pair that is not two numbers is skipped. */
    private fun pointsOf(text: String, height: Float): List<PdfPoint> = text.split(';')
        .mapNotNull { pointOf(it, height) }

    private fun pointOf(text: String, height: Float): PdfPoint? {
        val n = numbersOf(text)
        if (n.size != 2) return null
        return fromPdfSpace(n[0], n[1], height)
    }

    /** The numbers in a comma-separated text; a piece that is not a number is dropped. */
    private fun numbersOf(text: String): List<Float> = text.split(',', ' ')
        .filter { it.isNotBlank() }
        .mapNotNull { it.trim().toFloatOrNull()?.takeUnless { value -> value.isNaN() || value.isInfinite() } }

    private fun rectText(rect: PdfRect, height: Float): String =
        listOf(
            exchangeNumber(rect.left),
            exchangeNumber(height - rect.bottom),
            exchangeNumber(rect.right),
            exchangeNumber(height - rect.top),
        ).joinToString(",")

    private fun pointsText(points: List<PdfPoint>, height: Float): String = points.joinToString(";") { pointText(it, height) }

    /** One point in PDF space as `x,y`, the form XFDF gives a line's `start` and `end`. */
    private fun pointText(point: PdfPoint, height: Float): String {
        val (x, y) = toPdfSpace(point, height)
        return exchangeNumber(x) + "," + exchangeNumber(y)
    }

    private fun quadsText(a: PdfAnnotation, height: Float): String = a.quads.joinToString(",") { quad ->
        listOf(quad.upperLeft, quad.upperRight, quad.lowerLeft, quad.lowerRight).joinToString(",") { point ->
            val (x, y) = toPdfSpace(point, height)
            exchangeNumber(x) + "," + exchangeNumber(y)
        }
    }

    private fun childElements(parent: org.w3c.dom.Node): List<Element> {
        val out = ArrayList<Element>()
        val children = parent.childNodes
        for (index in 0 until children.length) {
            val node: Node = children.item(index)
            if (node.nodeType == Node.ELEMENT_NODE) out += node as Element
        }
        return out
    }

    private fun parse(xml: String): org.w3c.dom.Document {
        // Refused before parsing as well: Android's parser does not know the feature below, so setting it can fail silently and
        // leave a DOCTYPE's internal entities to expand. XFDF never needs a DOCTYPE.
        if (xml.contains("<!DOCTYPE", ignoreCase = true)) throw AnnotationExchangeException("The XFDF is not well formed: it has a DOCTYPE")
        try {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            // An imported file is untrusted: a DOCTYPE, and with it any external entity, is refused where the parser allows it.
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            return factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        } catch (error: Exception) {
            throw AnnotationExchangeException("The XFDF is not well formed: ${error.message}")
        }
    }

    private fun escapeAttribute(value: String): String = escapeText(value).replace("\"", "&quot;")

    private fun escapeText(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\r", "&#13;")
}
