// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.core.model.findAllIn
import app.openscanner.engine.pdf.viewer.PdfRect
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * The FDF (Forms Data Format) serialiser and parser for annotations (FR-ANN-012). An FDF file is PDF syntax: a header, one object
 * whose `/FDF` dictionary lists the annotations in `/Annots`, a trailer and `%%EOF`. Each annotation is a dictionary with the keys
 * the PDF specification gives its subtype (`/Subtype`, `/Rect`, `/C`, `/CA`, `/Contents`, `/T`, `/QuadPoints`, `/InkList`, `/L`, `/LE`,
 * `/BE`, `/CL`, `/IT`, `/State`, `/StateModel`, `/A`, `/Name` ...), with coordinates in PDF user space. A dashed border is the
 * border style `/BS << /W w /S /D /D [3 2] >>`; a solid one is `/BS << /W w >>`.
 *
 * Text is written as UTF-16BE with a byte-order mark, as the specification's text strings are. Two keys the specification does not
 * define carry what it has no key for: `/NM` names the annotation and `/IRT` names the one it replies to (both as text, so a reply
 * is linked by the number its parent is named by, as XFDF does), and `/OSDest` is the page a hyperlink jumps to. The reader also
 * resolves indirect annotation objects (`12 0 obj ... endobj` listed as `12 0 R`), which other tools write.
 *
 * A stamp's picture is written as `/OSImage` (hexadecimal JPEG bytes) with `/OSAspect`, and a file attachment's bytes as `/OSFile` with
 * `/OSMime`, both non-standard keys like `/NM`, so a tool that does not know them ignores them and the rest of the file still reads.
 */
object FdfCodec {
    private const val HEADER = "%FDF-1.2\n%âãÏÓ\n"
    private const val HEX_DIGITS = "0123456789ABCDEF"

    /** The FDF bytes for [annotations]. Annotations without an object number are named by their position in the list. */
    fun write(annotations: List<PdfAnnotation>, pageHeight: PageHeights): ByteArray {
        val out = StringBuilder()
        out.append(HEADER)
        out.append("1 0 obj\n<< /FDF << /Annots [\n")
        annotations.forEachIndexed { index, annotation ->
            out.append(annotationDictionary(annotation, index, pageHeight(annotation.page))).append('\n')
        }
        out.append("] >> >>\nendobj\n")
        out.append("trailer\n<< /Root 1 0 R >>\n%%EOF\n")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /**
     * The annotations in [bytes]. Throws [AnnotationExchangeException] when the bytes are not an FDF or their syntax is broken; a file
     * with no `/Annots` has none. An annotation whose subtype the app does not write is skipped.
     */
    fun read(bytes: ByteArray, pageHeight: PageHeights): List<PdfAnnotation> {
        val text = String(bytes, Charsets.ISO_8859_1)
        if (!text.startsWith("%FDF")) throw AnnotationExchangeException("The file is not an FDF")
        val at = text.indexOf("/Annots")
        if (at < 0) return emptyList()
        return try {
            val reader = FdfReader(text, at + "/Annots".length)
            val list = reader.resolve(reader.value()) as? List<*>
                ?: throw AnnotationExchangeException("The FDF /Annots is not an array")
            list.mapNotNull { item ->
                val dictionary = reader.resolve(item) as? PdfDict ?: return@mapNotNull null
                annotationOf(dictionary, pageHeight)
            }
        } catch (error: AnnotationExchangeException) {
            throw error
        } catch (error: RuntimeException) {
            throw AnnotationExchangeException("The FDF is not well formed: ${error.message}")
        }
    }

    private fun annotationDictionary(a: PdfAnnotation, index: Int, height: Float): String {
        val d = StringBuilder("<<")
        fun entry(key: String, value: String) {
            d.append(" /").append(key).append(' ').append(value)
        }
        entry("Subtype", "/" + ExchangeNames.subtypeName(a.kind))
        entry("Rect", "[" + rectText(a.rect, height) + "]")
        entry("C", colorArray(a.color))
        entry("CA", exchangeNumber(a.opacity))
        val dashes = if (a.dashed && a.kind.hasBorder) " /S /D /D [3 2]" else ""
        entry("BS", "<< /W " + exchangeNumber(a.borderWidth) + dashes + " >>")
        entry("Page", a.page.toString())
        entry("NM", textString(if (a.id > 0) a.id.toString() else "new-$index"))
        a.fill?.let { entry("IC", colorArray(it)) }
        if (a.author.isNotEmpty()) entry("T", textString(a.author))
        if (a.contents.isNotEmpty()) entry("Contents", textString(a.contents))
        if (a.inReplyTo > 0) entry("IRT", textString(a.inReplyTo.toString()))
        if (a.status != ReviewStatus.NONE) {
            entry("State", "/" + a.status.pdfState)
            entry("StateModel", "/Review")
        }
        if (a.cloudy) entry("BE", "<< /S /C /I 1 >>")
        if (a.kind == AnnotationKind.FREE_TEXT) {
            val appearance = "/Helv " + exchangeNumber(a.fontSize) + " Tf " +
                exchangeNumber(a.color.red) + " " + exchangeNumber(a.color.green) + " " + exchangeNumber(a.color.blue) + " rg"
            entry("DA", hexString(appearance.toByteArray(Charsets.ISO_8859_1)))
        }
        if (a.callout.isNotEmpty()) {
            entry("CL", "[" + pointsArray(a.callout, height) + "]")
            entry("IT", "/FreeTextCallout")
        }
        if (a.kind == AnnotationKind.LINE && a.vertices.size >= 2) {
            val (x1, y1) = toPdfSpace(a.vertices[0], height)
            val (x2, y2) = toPdfSpace(a.vertices[1], height)
            entry("L", "[" + exchangeNumber(x1) + " " + exchangeNumber(y1) + " " + exchangeNumber(x2) + " " + exchangeNumber(y2) + "]")
            entry("LE", "[/" + ExchangeNames.lineEndingName(a.lineStart) + " /" + ExchangeNames.lineEndingName(a.lineEnding) + "]")
        }
        if (a.quads.isNotEmpty()) entry("QuadPoints", "[" + quadsArray(a.quads, height) + "]")
        if (a.kind == AnnotationKind.INK && a.strokes.isNotEmpty()) {
            entry("InkList", "[" + a.strokes.joinToString(" ") { "[" + pointsArray(it, height) + "]" } + "]")
        }
        if (a.vertices.isNotEmpty() && a.kind != AnnotationKind.LINE) {
            entry("Vertices", "[" + pointsArray(a.vertices, height) + "]")
        }
        if (a.linkUri.isNotEmpty()) {
            entry("A", "<< /S /URI /URI " + hexString(a.linkUri.toByteArray(Charsets.UTF_8)) + " >>")
        }
        if (a.linkPage >= 0) entry("OSDest", a.linkPage.toString())
        if (a.kind == AnnotationKind.STAMP && a.stampName.isNotEmpty()) entry("Name", "/" + nameText(a.stampName))
        if (a.kind == AnnotationKind.FILE_ATTACHMENT) {
            entry("Name", "/Paperclip")
            val fileName = a.attachment?.name ?: "attachment"
            entry("FS", "<< /Type /Filespec /F " + textString(fileName) + " >>")
        }
        a.image?.let {
            entry("OSImage", hexString(it.jpeg))
            entry("OSAspect", exchangeNumber(it.aspect))
        }
        a.attachment?.let {
            entry("OSFile", hexString(it.bytes))
            entry("OSMime", textString(it.mimeType))
        }
        d.append(" >>")
        return d.toString()
    }

    private fun annotationOf(dictionary: PdfDict, pageHeight: PageHeights): PdfAnnotation? {
        val kind = ExchangeNames.kindOfSubtype(nameOf(dictionary["Subtype"])) ?: return null
        val page = numberOf(dictionary["Page"])?.toInt()?.coerceAtLeast(0) ?: 0
        val height = pageHeight(page)
        val raw = floatsOf(dictionary["Rect"])
        val rect = if (raw.size == 4) {
            PdfRect(raw[0], height - raw[3], raw[2], height - raw[1])
        } else {
            PdfRect(0f, 0f, 0f, 0f)
        }
        val quads = floatsOf(dictionary["QuadPoints"]).chunked(8).filter { it.size == 8 }.map { n ->
            PdfQuad(
                upperLeft = fromPdfSpace(n[0], n[1], height),
                upperRight = fromPdfSpace(n[2], n[3], height),
                lowerLeft = fromPdfSpace(n[4], n[5], height),
                lowerRight = fromPdfSpace(n[6], n[7], height),
            )
        }
        val strokes: List<List<PdfPoint>> = (
            (dictionary["InkList"] as? List<*>)
                ?.map { pointsOf(floatsOf(it), height) }
                ?.filter { it.isNotEmpty() }
        ).orEmpty()
        val vertices = if (kind == AnnotationKind.LINE) {
            val line = floatsOf(dictionary["L"])
            if (line.size == 4) {
                listOf(fromPdfSpace(line[0], line[1], height), fromPdfSpace(line[2], line[3], height))
            } else {
                emptyList()
            }
        } else {
            pointsOf(floatsOf(dictionary["Vertices"]), height)
        }
        val ending = dictionary["LE"] as? List<*>
        val callout = pointsOf(floatsOf(dictionary["CL"]), height).takeIf { it.size in 2..3 } ?: emptyList()
        val border = (dictionary["BS"] as? PdfDict)?.let { numberOf(it["W"]) }
            ?: floatsOf(dictionary["Border"]).getOrNull(2)
        val appearance = (dictionary["DA"] as? PdfString)?.let { String(it.bytes, Charsets.ISO_8859_1) }
        val fontSize = appearance?.let { Regex("([0-9]*\\.?[0-9]+)\\s+Tf").find(it)?.groupValues?.get(1)?.toFloatOrNull() }
        val linkDictionary = dictionary["A"] as? PdfDict
        val state = nameOf(dictionary["State"])
        val picture = (dictionary["OSImage"] as? PdfString)?.bytes?.takeIf { it.isNotEmpty() }?.let { jpeg ->
            val aspect = numberOf(dictionary["OSAspect"])?.takeIf { it > 0f }
                ?: (rect.width / rect.height).takeIf { it > 0f && it.isFinite() }
                ?: 1f
            PdfImage(jpeg, aspect)
        }
        val attachment = (dictionary["OSFile"] as? PdfString)?.bytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
            val fileName = (dictionary["FS"] as? PdfDict)?.let { textOf(it["F"]) }?.takeIf { it.isNotBlank() } ?: "attachment"
            val mimeType = textOf(dictionary["OSMime"])?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
            PdfAttachment(fileName, mimeType, bytes)
        }
        return PdfAnnotation(
            id = textOf(dictionary["NM"])?.toIntOrNull()?.takeIf { it > 0 } ?: 0,
            page = page,
            kind = kind,
            rect = rect,
            color = colorFromComponents(floatsOf(dictionary["C"])) ?: PdfColor.BLACK,
            opacity = unitOr(numberOf(dictionary["CA"]), 1f),
            borderWidth = nonNegativeOr(border, PdfAnnotation.DEFAULT_BORDER_WIDTH),
            fill = colorFromComponents(floatsOf(dictionary["IC"])),
            contents = textOf(dictionary["Contents"]).orEmpty(),
            quads = quads,
            strokes = strokes,
            vertices = vertices,
            lineStart = ExchangeNames.lineEndingOf(nameOf(ending?.getOrNull(0))),
            lineEnding = ExchangeNames.lineEndingOf(nameOf(ending?.getOrNull(1))),
            fontSize = nonNegativeOr(fontSize, PdfAnnotation.DEFAULT_FONT_SIZE),
            cloudy = (dictionary["BE"] as? PdfDict)?.let { nameOf(it["S"]) } == "C",
            dashed = kind.hasBorder && (dictionary["BS"] as? PdfDict)?.let { nameOf(it["S"]) } == "D",
            callout = callout,
            author = textOf(dictionary["T"]).orEmpty(),
            inReplyTo = textOf(dictionary["IRT"])?.toIntOrNull()?.takeIf { it > 0 } ?: 0,
            status = state?.let { ReviewStatus.fromPdfState(it) } ?: ReviewStatus.NONE,
            linkUri = (linkDictionary?.let { textOf(it["URI"]) }).orEmpty(),
            linkPage = numberOf(dictionary["OSDest"])?.toInt()?.takeIf { it >= 0 } ?: -1,
            stampName = if (kind == AnnotationKind.STAMP) nameOf(dictionary["Name"]).orEmpty() else "",
            image = picture,
            attachment = attachment,
        )
    }

    private fun pointsOf(numbers: List<Float>, height: Float): List<PdfPoint> = numbers.chunked(2)
        .filter { it.size == 2 }
        .map { fromPdfSpace(it[0], it[1], height) }

    private fun rectText(rect: PdfRect, height: Float): String = listOf(
        exchangeNumber(rect.left),
        exchangeNumber(height - rect.bottom),
        exchangeNumber(rect.right),
        exchangeNumber(height - rect.top),
    ).joinToString(" ")

    private fun pointsArray(points: List<PdfPoint>, height: Float): String = points.joinToString(" ") { point ->
        val (x, y) = toPdfSpace(point, height)
        exchangeNumber(x) + " " + exchangeNumber(y)
    }

    private fun quadsArray(quads: List<PdfQuad>, height: Float): String = quads.joinToString(" ") { quad ->
        listOf(quad.upperLeft, quad.upperRight, quad.lowerLeft, quad.lowerRight).joinToString(" ") { point ->
            val (x, y) = toPdfSpace(point, height)
            exchangeNumber(x) + " " + exchangeNumber(y)
        }
    }

    private fun colorArray(color: PdfColor): String =
        "[" + exchangeNumber(color.red) + " " + exchangeNumber(color.green) + " " + exchangeNumber(color.blue) + "]"

    /** A text string: UTF-16BE behind a byte-order mark, in hexadecimal, so any character survives. */
    private fun textString(text: String): String =
        hexString(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE))

    private fun hexString(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2 + 2).append('<')
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            out.append(HEX_DIGITS[value shr 4]).append(HEX_DIGITS[value and 0xF])
        }
        return out.append('>').toString()
    }

    /** A name as PDF syntax writes it: characters outside the regular set are written as `#xx`. */
    private fun nameText(name: String): String {
        val out = StringBuilder()
        for (c in name) {
            if ((c.isLetterOrDigit() && c.code < 128) || c == '-' || c == '_' || c == '.') {
                out.append(c)
            } else {
                out.append('#').append(String.format(Locale.ROOT, "%02X", c.code and 0xFF))
            }
        }
        return out.toString()
    }

    private fun nameOf(value: Any?): String? = (value as? PdfName)?.name

    private fun textOf(value: Any?): String? = when (value) {
        is PdfString -> decodeText(value.bytes)
        else -> null
    }

    private fun decodeText(bytes: ByteArray): String =
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        } else {
            String(bytes, Charsets.UTF_8)
        }

    private fun numberOf(value: Any?): Float? {
        val number = value as? Float ?: return null
        return number.takeUnless { it.isNaN() || it.isInfinite() }
    }

    private fun floatsOf(value: Any?): List<Float> = (value as? List<*>)?.mapNotNull { numberOf(it) } ?: emptyList()
}

/** An `n g obj` header: the object number and generation, which is followed by the object's value. */
private val OBJECT_HEADER = Regex("(?<![0-9])([0-9]+)\\s+([0-9]+)\\s+obj")

/**
 * Where each object of [text] starts: the position after its header, keyed by number and generation. The first header of a number
 * wins, as the first match of a search would, so a file that repeats an object keeps the same reading.
 */
private fun objectHeaders(text: String): Map<Pair<Int, Int>, Int> {
    val out = HashMap<Pair<Int, Int>, Int>()
    for (match in OBJECT_HEADER.findAllIn(text)) {
        val number = match.groupValues[1].toIntOrNull() ?: continue
        val generation = match.groupValues[2].toIntOrNull() ?: continue
        out.putIfAbsent(number to generation, match.range.last + 1)
    }
    return out
}

/** A dictionary read from an FDF: its entries by key, without the slash. */
private class PdfDict(private val entries: Map<String, Any?>) {
    operator fun get(key: String): Any? = entries[key]
}

/** A name read from an FDF, decoded from its `#xx` escapes. */
private class PdfName(val name: String)

/** A string read from an FDF, as its bytes. */
private class PdfString(val bytes: ByteArray)

/** An indirect reference read from an FDF, to be resolved by the reader. */
private class PdfRef(val number: Int, val generation: Int)

/**
 * A reader of PDF objects from FDF text, starting at [start]. Values it cannot read make the reader throw, so a broken file is
 * refused rather than read in part.
 */
private class FdfReader(
    private val text: String,
    start: Int,
    /** The `n g obj` headers of the file, found once and shared by every reader of it, so a reference is a lookup and not a search. */
    private val headers: Lazy<Map<Pair<Int, Int>, Int>> = lazy { objectHeaders(text) },
) {
    private var pos = start

    /**
     * How many arrays and dictionaries the reader is inside. An imported file is untrusted, and a few thousand nested `[` would
     * otherwise overflow the stack, which no caller's catch takes (A4a-005): the import is refused instead.
     */
    private var depth = 0

    private fun enter() {
        if (++depth > MAX_DEPTH) throw AnnotationExchangeException("The FDF nests deeper than $MAX_DEPTH levels")
    }

    /** The next value after the current position. */
    fun value(): Any? {
        skipSpace()
        if (pos >= text.length) throw AnnotationExchangeException("The FDF ends early")
        return when (text[pos]) {
            '<' -> if (text.startsWith("<<", pos)) dictionary() else hexString()
            '[' -> array()
            '(' -> literalString()
            '/' -> name()
            else -> bareValue()
        }
    }

    /** The object an indirect reference names, found by its `n g obj` header, or null when the file has no such object. */
    fun resolve(value: Any?): Any? {
        if (value !is PdfRef) return value
        val body = headers.value[value.number to value.generation] ?: return null
        return FdfReader(text, body, headers).value()
    }

    private fun skipSpace() {
        while (pos < text.length) {
            val c = text[pos]
            if (c == '%') {
                while (pos < text.length && text[pos] != '\n' && text[pos] != '\r') pos++
            } else if (c.isWhitespace()) {
                pos++
            } else {
                return
            }
        }
    }

    private fun dictionary(): PdfDict {
        pos += 2
        enter()
        val entries = LinkedHashMap<String, Any?>()
        while (true) {
            skipSpace()
            if (pos >= text.length) throw AnnotationExchangeException("A dictionary in the FDF is not closed")
            if (text.startsWith(">>", pos)) {
                pos += 2
                depth--
                return PdfDict(entries)
            }
            val key = value() as? PdfName ?: throw AnnotationExchangeException("A dictionary key in the FDF is not a name")
            entries[key.name] = value()
        }
    }

    private fun array(): List<Any?> {
        pos++
        enter()
        val items = ArrayList<Any?>()
        while (true) {
            skipSpace()
            if (pos >= text.length) throw AnnotationExchangeException("An array in the FDF is not closed")
            if (text[pos] == ']') {
                pos++
                depth--
                return items
            }
            items += value()
        }
    }

    private fun hexString(): PdfString {
        pos++
        val digits = StringBuilder()
        while (pos < text.length && text[pos] != '>') {
            if (Character.digit(text[pos], 16) >= 0) digits.append(text[pos])
            pos++
        }
        if (pos >= text.length) throw AnnotationExchangeException("A hexadecimal string in the FDF is not closed")
        pos++
        if (digits.length % 2 == 1) digits.append('0')
        return PdfString(ByteArray(digits.length / 2) { digits.substring(2 * it, 2 * it + 2).toInt(16).toByte() })
    }

    private fun literalString(): PdfString {
        pos++
        val out = ByteArrayOutputStream()
        var depth = 1
        while (pos < text.length) {
            val c = text[pos++]
            when (c) {
                '\\' -> {
                    if (pos >= text.length) break
                    val escaped = text[pos++]
                    when (escaped) {
                        'n' -> {
                            out.write(10)
                        }

                        'r' -> {
                            out.write(13)
                        }

                        't' -> {
                            out.write(9)
                        }

                        'b' -> {
                            out.write(8)
                        }

                        'f' -> {
                            out.write(12)
                        }

                        '\n', '\r' -> {
                            Unit
                        }

                        in '0'..'7' -> {
                            var code = escaped - '0'
                            var digits = 0
                            while (digits < 2 && pos < text.length && text[pos] in '0'..'7') {
                                code = code * 8 + (text[pos] - '0')
                                pos++
                                digits++
                            }
                            out.write(code)
                        }

                        else -> {
                            out.write(escaped.code)
                        }
                    }
                }

                '(' -> {
                    depth++
                    out.write(c.code)
                }

                ')' -> {
                    depth--
                    if (depth == 0) return PdfString(out.toByteArray())
                    out.write(c.code)
                }

                else -> {
                    out.write(c.code)
                }
            }
        }
        throw AnnotationExchangeException("A literal string in the FDF is not closed")
    }

    private fun name(): PdfName {
        pos++
        val out = StringBuilder()
        while (pos < text.length && !isDelimiter(text[pos])) {
            val c = text[pos]
            if (c == '#' && pos + 2 < text.length &&
                Character.digit(text[pos + 1], 16) >= 0 && Character.digit(text[pos + 2], 16) >= 0
            ) {
                out.append(text.substring(pos + 1, pos + 3).toInt(16).toChar())
                pos += 3
            } else {
                out.append(c)
                pos++
            }
        }
        return PdfName(out.toString())
    }

    /** A number, a reference (`n g R`), a boolean or null. */
    private fun bareValue(): Any? {
        val token = word()
        when (token) {
            "true" -> return true
            "false" -> return false
            "null" -> return null
        }
        val number = token.toFloatOrNull() ?: throw AnnotationExchangeException("An unexpected token in the FDF: $token")
        val whole = token.toIntOrNull()
        if (whole != null) {
            val save = pos
            skipSpace()
            val generation = word().toIntOrNull()
            skipSpace()
            val marker = word()
            if (generation != null && marker == "R") return PdfRef(whole, generation)
            pos = save
        }
        return number
    }

    private fun word(): String {
        val start = pos
        while (pos < text.length && !isDelimiter(text[pos])) pos++
        return text.substring(start, pos)
    }

    private fun isDelimiter(c: Char): Boolean = c.isWhitespace() || c in "()<>[]{}/%"

    private companion object {
        /** Far deeper than any FDF an annotation tool writes (an ink list is three levels), far shallower than the stack. */
        const val MAX_DEPTH = 64
    }
}
