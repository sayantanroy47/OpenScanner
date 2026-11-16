// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.engine.pdf.viewer.PdfRect
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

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
 * A stamp's picture and a file attachment's bytes are carried as base64 child elements, `<image aspect="...">` and
 * `<embedded-file>`, so a recovery copy restores them. A file without them reads as before: the annotation comes back without its
 * picture or audio, and nothing else is lost.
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
        val picture = a.image
        val file = a.attachment
        if (!hasInk && !hasContents && picture == null && file == null) {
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
        if (picture != null) {
            out.append("<image aspect=\"").append(exchangeNumber(picture.aspect)).append("\">")
                .append(Base64.getEncoder().encodeToString(picture.jpeg)).append("</image>\n")
        }
        if (file != null) {
            out.append("<embedded-file>").append(Base64.getEncoder().encodeToString(file.bytes)).append("</embedded-file>\n")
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
        val boundsRect = if (rawRect.size == 4)
            rect
        else
            boundsOf(
                quads.flatMap { listOf(it.upperLeft, it.upperRight, it.lowerLeft, it.lowerRight) } + strokes.flatten() + vertices,
            )
        val picture = childElements(element).firstOrNull { it.nodeName == "image" }?.let { pictureOf(it, boundsRect) }
        val attachment = childElements(element).firstOrNull { it.nodeName == "embedded-file" }?.let { fileOf(element, it) }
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
            image = picture,
            attachment = attachment,
        )
    }

    /** A stamp's picture from its `<image>` element; null when the bytes are missing or not base64. */
    private fun pictureOf(element: Element, box: PdfRect): PdfImage? {
        val jpeg = base64Of(element) ?: return null
        val aspect = element.getAttribute("aspect").toFloatOrNull()?.takeIf { it > 0f && it.isFinite() }
            ?: (box.width / box.height).takeIf { it > 0f && it.isFinite() }
            ?: 1f
        return PdfImage(jpeg, aspect)
    }

    /**
     * A file attachment's bytes from its `<embedded-file>` element, named by the annotation's `filename` and `mimetype`; null when
     * the bytes are missing or not base64.
     */
    private fun fileOf(annotation: Element, element: Element): PdfAttachment? {
        val bytes = base64Of(element) ?: return null
        val name = annotation.getAttribute("filename").takeIf { it.isNotBlank() } ?: "attachment"
        val mimeType = annotation.getAttribute("mimetype").takeIf { it.isNotBlank() } ?: "application/octet-stream"
        return PdfAttachment(name, mimeType, bytes)
    }

    /** The bytes of an element's base64 text. The MIME decoder skips line breaks and other stray characters; null when nothing is left. */
    private fun base64Of(element: Element): ByteArray? {
        val bytes = try {
            Base64.getMimeDecoder().decode(element.textContent)
        } catch (malformed: IllegalArgumentException) {
            return null
        }
        return bytes.takeIf { it.isNotEmpty() }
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
            // A file saved as UTF-8 with a byte-order mark (Notepad does this) starts with U+FEFF, which the parser refuses before the root.
            return factory.newDocumentBuilder().parse(InputSource(StringReader(xml.removePrefix("\uFEFF"))))
        } catch (error: Exception) {
            throw AnnotationExchangeException("The XFDF is not well formed: ${error.message}")
        }
    }

    /**
     * An attribute value. Tab and line feed are written as references, because a parser turns the raw characters into spaces and a
     * name or link would come back changed.
     */
    private fun escapeAttribute(value: String): String = escapeText(value)
        .replace("\"", "&quot;")
        .replace("\t", "&#9;")
        .replace("\n", "&#10;")

    /**
     * Element text and attribute values as XML. Characters XML 1.0 does not allow (control characters other than tab, line feed and
     * carriage return, and U+FFFE, U+FFFF) are dropped: a document holding one cannot be read back at all, and pasted text can carry them.
     */
    private fun escapeText(value: String): String {
        val out = StringBuilder(value.length)
        for (ch in value) {
            when {
                ch == '&' -> out.append("&amp;")
                ch == '<' -> out.append("&lt;")
                ch == '>' -> out.append("&gt;")
                ch == '\r' -> out.append("&#13;")
                ch == '\t' || ch == '\n' -> out.append(ch)
                ch.code < CONTROL_LIMIT || ch == '\uFFFE' || ch == '\uFFFF' -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    /** The first character code that is not a control character. */
    private const val CONTROL_LIMIT = 0x20
}
