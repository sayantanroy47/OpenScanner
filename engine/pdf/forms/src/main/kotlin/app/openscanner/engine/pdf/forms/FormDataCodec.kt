// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.DocumentBuilderFactory

/**
 * One field's value in a form-data file (M4 4.2, FR-FRM-008): the field's fully qualified name and its value or values. A check box or
 * radio value is a name (`Yes`, `Off`), which [isName] keeps so the file says what it is; a text value is a string.
 */
data class FormDataEntry(
    val name: String,
    val values: List<String>,
    val isName: Boolean = false,
)

/** A form-data file that cannot be read: not an FDF or XFDF file, or damaged past what the reader follows. */
class FormDataException(message: String) : Exception(message)

/**
 * Form data in FDF (the PDF form-data format, FR-FRM-008): the field values a form holds, as a small PDF-syntax file that another PDF
 * reader or the form it came from can fill. [write] writes a file a PDF reader opens; [read] reads what the common writers produce, and
 * ignores what it does not use (signatures, annotations, the file the data belongs to).
 */
object FdfFormat {
    private const val HEADER = "%FDF-1.2\n"
    private const val BINARY_COMMENT = "%âãÏÓ\n"

    /** The bytes of an FDF file with one field per entry. The file is ASCII apart from its binary comment line. */
    fun write(entries: List<FormDataEntry>): ByteArray {
        val out = StringBuilder()
        out.append(HEADER).append(BINARY_COMMENT)
        out.append("1 0 obj\n<< /FDF << /Fields [\n")
        for (entry in entries) {
            out.append("<< /T ").append(text(entry.name))
            when (entry.values.size) {
                0 -> out.append(" /V ()")
                1 -> out.append(" /V ").append(if (entry.isName) name(entry.values[0]) else text(entry.values[0]))
                else -> out.append(" /V [").append(entry.values.joinToString(" ") { text(it) }).append("]")
            }
            out.append(" >>\n")
        }
        out.append("] >> >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n")
        return out.toString().toByteArray(Charsets.ISO_8859_1)
    }

    /** The entries of an FDF file. Fields under a parent take the parent's name before theirs, joined with a dot. */
    fun read(bytes: ByteArray): List<FormDataEntry> {
        val header = String(bytes, Charsets.ISO_8859_1)
        val at = header.indexOf("/Fields")
        if (at < 0) throw FormDataException("The file has no form fields")
        val reader = PdfSyntaxReader(bytes)
        reader.seek(at + "/Fields".length)
        val list = reader.value() as? PdfValue.Arr ?: throw FormDataException("The fields are not a list")
        val out = ArrayList<FormDataEntry>()
        for (item in list.items) collect(item, "", out)
        return out
    }

    private fun collect(node: PdfValue, prefix: String, out: MutableList<FormDataEntry>) {
        if (node !is PdfValue.Dict) return
        val partial = (node.entries["T"] as? PdfValue.Text)?.let { pdfText(it.bytes) }
        val full = when {
            partial == null -> prefix
            prefix.isEmpty() -> partial
            else -> "$prefix.$partial"
        }
        val value = node.entries["V"]
        if (value != null && full.isNotEmpty()) {
            valuesOf(value)?.let { (values, isName) -> out += FormDataEntry(full, values, isName) }
        }
        (node.entries["Kids"] as? PdfValue.Arr)?.items?.forEach { collect(it, full, out) }
    }

    /** The values a `/V` entry holds, and whether they are names; null for a value a form can not hold. */
    private fun valuesOf(value: PdfValue): Pair<List<String>, Boolean>? = when (value) {
        is PdfValue.Text -> listOf(pdfText(value.bytes)) to false

        is PdfValue.Name -> listOf(value.text) to true

        is PdfValue.Arr -> value.items.mapNotNull { item ->
            when (item) {
                is PdfValue.Text -> pdfText(item.bytes)
                is PdfValue.Name -> item.text
                else -> null
            }
        } to false

        else -> null
    }

    /** A PDF string: literal when it is printable ASCII, otherwise UTF-16BE in hex with its byte-order mark. */
    internal fun text(value: String): String {
        if (value.all { it.code in PRINTABLE_FROM..PRINTABLE_TO }) {
            val out = StringBuilder("(")
            for (char in value) {
                if (char == '(' || char == ')' || char == '\\') out.append('\\')
                out.append(char)
            }
            return out.append(')').toString()
        }
        val hex = StringBuilder("<FEFF")
        for (char in value) hex.append(char.code.toString(16).padStart(4, '0').uppercase())
        return hex.append('>').toString()
    }

    /** A PDF name: its bytes as UTF-8, with every byte that is not a plain character written as `#` and two hex digits. */
    internal fun name(value: String): String {
        val out = StringBuilder("/")
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val code = byte.toInt() and 0xFF
            if (code in PRINTABLE_FROM..PRINTABLE_TO && code.toChar() !in NAME_DELIMITERS) {
                out.append(code.toChar())
            } else {
                out.append('#').append(code.toString(16).padStart(2, '0').uppercase())
            }
        }
        return out.toString()
    }

    private const val PRINTABLE_FROM: Int = 0x21
    private const val PRINTABLE_TO: Int = 0x7E
    private const val NAME_DELIMITERS: String = "()<>[]{}/%#"
}

/**
 * Form data in XFDF (the XML form-data format): the same values as [FdfFormat], as an XML document. [read] refuses a document that carries a
 * DOCTYPE declaration, so an entity cannot pull in another file.
 */
object XfdfFormat {
    /** The UTF-8 bytes of an XFDF document with one `field` per entry. */
    fun write(entries: List<FormDataEntry>): ByteArray {
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<xfdf xmlns=\"http://ns.adobe.com/xfdf/\" xml:space=\"preserve\">\n<fields>\n")
        for (entry in entries) {
            out.append("<field name=\"").append(escape(entry.name)).append("\">")
            for (value in entry.values) out.append("<value>").append(escape(value)).append("</value>")
            out.append("</field>\n")
        }
        out.append("</fields>\n</xfdf>\n")
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /** The entries of an XFDF document; a field inside another field takes its parent's name, joined with a dot. */
    fun read(bytes: ByteArray): List<FormDataEntry> {
        // Refused before parsing as well: Android's parser does not know the feature below, so setting it can fail silently and
        // leave a DOCTYPE's internal entities to expand. XFDF never needs a DOCTYPE.
        if (declaresDoctype(bytes)) throw FormDataException("The file is not an XFDF document")
        val document = try {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            factory.isExpandEntityReferences = false
            factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        } catch (error: Exception) {
            throw FormDataException("The file is not an XFDF document")
        }
        val root = document.documentElement
        if (root == null || root.tagName != "xfdf") throw FormDataException("The file is not an XFDF document")
        val out = ArrayList<FormDataEntry>()
        for (fields in childElements(root, "fields")) {
            for (field in childElements(fields, "field")) collect(field, "", out, depth = 1)
        }
        return out
    }

    /**
     * True when [bytes], read as UTF-8, UTF-16 (by its byte-order mark) or UTF-16 in either byte order without one, hold a DOCTYPE
     * declaration. An XML parser finds the encoding of a document with no mark from its first characters, so a UTF-16LE document with
     * no mark must be checked here too, or its DOCTYPE would get past this guard.
     */
    private fun declaresDoctype(bytes: ByteArray): Boolean =
        listOf(Charsets.UTF_8, Charsets.UTF_16, Charsets.UTF_16BE, Charsets.UTF_16LE).any { charset ->
            String(bytes, charset).contains(DOCTYPE, ignoreCase = true)
        }

    private const val DOCTYPE = "<!DOCTYPE"

    /**
     * The deepest a field may nest inside fields. The walk is recursive, so a document nested further is refused, as the FDF reader
     * refuses it: a crafted file must not overflow the stack and end the app (the designer's import catches exceptions, not errors).
     */
    private const val MAX_NESTING: Int = 64

    private fun collect(field: Element, prefix: String, out: MutableList<FormDataEntry>, depth: Int) {
        if (depth > MAX_NESTING) throw FormDataException("The file nests its fields too deeply")
        val own = field.getAttribute("name")
        val full = when {
            prefix.isEmpty() -> own
            own.isEmpty() -> prefix
            else -> "$prefix.$own"
        }
        val values = childElements(field, "value").map { it.textContent }
        if (values.isNotEmpty() && full.isNotEmpty()) out += FormDataEntry(full, values)
        for (child in childElements(field, "field")) collect(child, full, out, depth + 1)
    }

    private fun childElements(parent: Element, tag: String): List<Element> {
        val nodes = parent.childNodes
        val out = ArrayList<Element>()
        for (index in 0 until nodes.length) {
            val node: Node = nodes.item(index)
            if (node is Element && node.tagName == tag) out += node
        }
        return out
    }

    /**
     * [value] as XML text. Carriage returns are written as a character reference, since an XML parser turns a raw one into a line feed and
     * a value with a CR LF would come back changed. Control characters XML 1.0 does not allow are left out: a document holding one cannot
     * be read back at all, and the value is kept everywhere else.
     */
    private fun escape(value: String): String {
        val out = StringBuilder(value.length)
        for (char in value) {
            when {
                char == '&' -> out.append("&amp;")
                char == '<' -> out.append("&lt;")
                char == '>' -> out.append("&gt;")
                char == '"' -> out.append("&quot;")
                char == '\'' -> out.append("&apos;")
                char == '\r' -> out.append("&#13;")
                char == '\t' || char == '\n' || char.code >= SPACE -> if (char.code !in NOT_XML_CHARS) out.append(char)
                else -> Unit
            }
        }
        return out.toString()
    }

    /** The first character that is not a control character. Tab and line feed are below it, and are kept. */
    private const val SPACE: Int = 0x20

    /** The two code points XML 1.0 never allows, besides control characters. */
    private val NOT_XML_CHARS: IntRange = 0xFFFE..0xFFFF
}

/**
 * Reads a form-data file of either format, told apart by its content: an XFDF document begins with a tag, an FDF file with its PDF
 * header. A UTF-8 byte-order mark and white space before the first character do not count, as an XML editor writes them.
 */
object FormDataFiles {
    private val UTF8_BOM: ByteArray = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /**
     * The entries of [bytes], read as XFDF when its first character is `<` and as FDF otherwise. Throws [FormDataException] for a file
     * that is neither.
     */
    fun read(bytes: ByteArray): List<FormDataEntry> {
        val start = if (bytes.size >= UTF8_BOM.size && bytes.copyOfRange(0, UTF8_BOM.size).contentEquals(UTF8_BOM)) UTF8_BOM.size else 0
        val first = (start until bytes.size).firstOrNull { !isSpace(bytes[it].toInt()) }
            ?: throw FormDataException("The file is empty")
        return if (bytes[first] == '<'.code.toByte()) XfdfFormat.read(bytes) else FdfFormat.read(bytes)
    }

    private fun isSpace(code: Int): Boolean = code == 0x20 || code == 0x09 || code == 0x0A || code == 0x0D || code == 0x0C
}

/** The text of a PDF string: UTF-16BE when it starts with a byte-order mark, otherwise UTF-8, and Latin-1 when it is not UTF-8. */
internal fun pdfText(bytes: ByteArray): String {
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (error: CharacterCodingException) {
        String(bytes, Charsets.ISO_8859_1)
    }
}

/** The objects [PdfSyntaxReader] reads: the ones an FDF field list is made of. Numbers, booleans, nulls and references are [Other]. */
internal sealed interface PdfValue {
    class Text(val bytes: ByteArray) : PdfValue

    class Name(val text: String) : PdfValue

    class Arr(val items: List<PdfValue>) : PdfValue

    class Dict(val entries: Map<String, PdfValue>) : PdfValue

    object Other : PdfValue
}

/**
 * Reads PDF objects from [data] (the subset an FDF file uses), from a position the caller sets. A malformed object throws
 * [FormDataException]; the reader never reads past the end of [data].
 */
internal class PdfSyntaxReader(private val data: ByteArray) {
    private var pos: Int = 0

    fun seek(index: Int) {
        pos = index
    }

    /**
     * How deeply arrays and dictionaries may nest. A file that nests further is refused, so a crafted file cannot overflow the stack
     * of the reader, which is recursive.
     */
    private var depth: Int = 0

    /** The next object, after any white space and comments. */
    fun value(): PdfValue {
        if (++depth > MAX_NESTING) throw FormDataException("The file nests its data too deeply")
        try {
            return objectHere()
        } finally {
            depth--
        }
    }

    private fun objectHere(): PdfValue {
        skipSpace()
        if (pos >= data.size) throw FormDataException("The file ends in the middle of its data")
        return when (byteAt(pos).toChar()) {
            '(' -> PdfValue.Text(literal())
            '<' -> if (byteAt(pos + 1).toChar() == '<') dictionary() else PdfValue.Text(hex())
            '[' -> array()
            '/' -> PdfValue.Name(name())
            else -> token()
        }
    }

    private fun byteAt(index: Int): Int = if (index < data.size) data[index].toInt() and 0xFF else 0

    private fun isSpace(code: Int): Boolean = code == 0 || code == 9 || code == 10 || code == 12 || code == 13 || code == 32

    private fun isDelimiter(code: Int): Boolean = "()<>[]{}/%".indexOf(code.toChar()) >= 0

    private fun skipSpace() {
        while (pos < data.size) {
            val code = byteAt(pos)
            if (isSpace(code)) {
                pos++
            } else if (code == '%'.code) {
                while (pos < data.size && byteAt(pos) != 10 && byteAt(pos) != 13) pos++
            } else {
                return
            }
        }
    }

    private fun regularWord(): String {
        val start = pos
        while (pos < data.size && !isSpace(byteAt(pos)) && !isDelimiter(byteAt(pos))) pos++
        return String(data, start, pos - start, Charsets.ISO_8859_1)
    }

    /** A number, a boolean, a null, or a reference `n g R`, which the reader keeps as [PdfValue.Other]. */
    private fun token(): PdfValue {
        val word = regularWord()
        if (word.isEmpty()) throw FormDataException("An unexpected character in the file")
        if (word.toIntOrNull() != null) {
            val mark = pos
            skipSpace()
            val generation = regularWord()
            skipSpace()
            val keyword = regularWord()
            if (generation.toIntOrNull() != null && keyword == "R") return PdfValue.Other
            pos = mark
        }
        return PdfValue.Other
    }

    private fun name(): String {
        pos++
        val out = ByteArrayOutputStream()
        while (pos < data.size && !isSpace(byteAt(pos)) && !isDelimiter(byteAt(pos))) {
            val code = byteAt(pos)
            if (code == '#'.code && pos + 2 < data.size && hexValue(byteAt(pos + 1)) >= 0 && hexValue(byteAt(pos + 2)) >= 0) {
                out.write(hexValue(byteAt(pos + 1)) * 16 + hexValue(byteAt(pos + 2)))
                pos += 3
            } else {
                out.write(code)
                pos++
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun literal(): ByteArray {
        pos++
        val out = ByteArrayOutputStream()
        var depth = 1
        while (true) {
            if (pos >= data.size) throw FormDataException("A string in the file is not closed")
            val code = byteAt(pos++)
            when (code) {
                '('.code -> {
                    depth++
                    out.write(code)
                }

                ')'.code -> {
                    depth--
                    if (depth == 0) return out.toByteArray()
                    out.write(code)
                }

                '\\'.code -> {
                    escape(out)
                }

                else -> {
                    out.write(code)
                }
            }
        }
    }

    /** One escape sequence of a literal string, whose backslash is already read. */
    private fun escape(out: ByteArrayOutputStream) {
        if (pos >= data.size) throw FormDataException("A string in the file is not closed")
        val code = byteAt(pos++)
        when (code) {
            'n'.code -> {
                out.write(10)
            }

            'r'.code -> {
                out.write(13)
            }

            't'.code -> {
                out.write(9)
            }

            'b'.code -> {
                out.write(8)
            }

            'f'.code -> {
                out.write(12)
            }

            10 -> {
                Unit
            }

            13 -> {
                if (byteAt(pos) == 10) pos++
            }

            in '0'.code..'7'.code -> {
                var value = code - '0'.code
                var digits = 1
                while (digits < 3 && byteAt(pos) in '0'.code..'7'.code) {
                    value = value * 8 + (byteAt(pos++) - '0'.code)
                    digits++
                }
                out.write(value and 0xFF)
            }

            else -> {
                out.write(code)
            }
        }
    }

    private fun hex(): ByteArray {
        pos++
        val digits = StringBuilder()
        while (true) {
            if (pos >= data.size) throw FormDataException("A hex string in the file is not closed")
            val code = byteAt(pos++)
            if (code == '>'.code) break
            if (hexValue(code) >= 0) digits.append(code.toChar())
        }
        if (digits.length % 2 == 1) digits.append('0')
        return ByteArray(digits.length / 2) { index ->
            (hexValue(digits[2 * index].code) * 16 + hexValue(digits[2 * index + 1].code)).toByte()
        }
    }

    private fun array(): PdfValue {
        pos++
        val items = ArrayList<PdfValue>()
        while (true) {
            skipSpace()
            if (pos >= data.size) throw FormDataException("An array in the file is not closed")
            if (byteAt(pos) == ']'.code) {
                pos++
                return PdfValue.Arr(items)
            }
            items += value()
        }
    }

    private fun dictionary(): PdfValue {
        pos += 2
        val entries = LinkedHashMap<String, PdfValue>()
        while (true) {
            skipSpace()
            if (pos >= data.size) throw FormDataException("A dictionary in the file is not closed")
            if (byteAt(pos) == '>'.code && byteAt(pos + 1) == '>'.code) {
                pos += 2
                return PdfValue.Dict(entries)
            }
            val key = value()
            if (key !is PdfValue.Name) throw FormDataException("A dictionary key in the file is not a name")
            entries[key.text] = value()
        }
    }

    private fun hexValue(code: Int): Int = when (code) {
        in '0'.code..'9'.code -> code - '0'.code
        in 'a'.code..'f'.code -> code - 'a'.code + 10
        in 'A'.code..'F'.code -> code - 'A'.code + 10
        else -> -1
    }

    private companion object {
        /** The deepest nesting of arrays and dictionaries an FDF field list is read with. A form's data nests three or four deep. */
        const val MAX_NESTING: Int = 64
    }
}
