// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.nio.charset.Charset

/**
 * An XML pull parser over [bytes], which reads the encoding from the prolog (`encoding="windows-1251"` and the like) and falls back to
 * UTF-8 for a name the platform does not know. The text is decoded first, so the parser never meets a byte it has to guess at, and
 * element names are not namespace-processed: a name is the one the file wrote, such as `opf:item` or `l:href`.
 */
internal fun xmlPullParser(bytes: ByteArray): XmlPullParser {
    val parser = Xml.newPullParser()
    parser.setInput(StringReader(decodeXml(bytes)))
    return parser
}

/** The text of an XML document, decoded with the encoding its prolog names, or UTF-8 when it names none. */
internal fun decodeXml(bytes: ByteArray): String {
    val head = String(bytes, 0, minOf(bytes.size, PROLOG_BYTES), Charsets.ISO_8859_1)
    val declared = ENCODING.find(head)?.groupValues?.get(1)
    val charset = declared?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    val hasUtf8Bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    val skip = if (hasUtf8Bom) 3 else 0
    return String(bytes, skip, bytes.size - skip, charset)
}

/** The local part of an element or attribute name: `opf:item` is `item`. */
internal fun localName(raw: String?): String = raw?.substringAfter(':') ?: ""

private const val PROLOG_BYTES = 256
private val ENCODING = Regex("""encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")
