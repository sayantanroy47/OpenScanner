// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Turns the bytes of a text file into a string, choosing the encoding the file is most likely to be in (FR-CNV-011).
 *
 * A byte-order mark decides first: UTF-8 (EF BB BF), UTF-16 little-endian (FF FE) or big-endian (FE FF). Without one, the bytes
 * are UTF-8 when every byte sequence is valid UTF-8, which is true of plain ASCII and of most modern files. Anything else is read as
 * ISO-8859-1, which maps every byte to a character, so no file fails to open and nothing is silently dropped.
 */
object TextDecoding {
    /** The encoding [bytes] are read as. */
    fun charsetOf(bytes: ByteArray): Charset = when {
        startsWith(bytes, UTF8_BOM) -> Charsets.UTF_8
        startsWith(bytes, UTF16_LE_BOM) -> Charsets.UTF_16LE
        startsWith(bytes, UTF16_BE_BOM) -> Charsets.UTF_16BE
        isValidUtf8(bytes) -> Charsets.UTF_8
        else -> Charsets.ISO_8859_1
    }

    /**
     * The text of [bytes], with any byte-order mark left out. The same choice as [charsetOf], but the bytes are converted once: a
     * file without a mark is decoded as UTF-8 in one strict pass, and only a file that is not UTF-8 is read as ISO-8859-1.
     */
    fun decode(bytes: ByteArray): String {
        val marked = markedCharset(bytes)
        if (marked != null) {
            val skip = bomLength(bytes, marked)
            return String(bytes, skip, bytes.size - skip, marked)
        }
        return strictUtf8(bytes) ?: String(bytes, Charsets.ISO_8859_1)
    }

    /** The text of [bytes] when they are well-formed UTF-8, or null when they are not. */
    private fun strictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (notUtf8: CharacterCodingException) {
        null
    }

    /** The encoding a byte-order mark names, or null when there is none. */
    private fun markedCharset(bytes: ByteArray): Charset? = when {
        startsWith(bytes, UTF8_BOM) -> Charsets.UTF_8
        startsWith(bytes, UTF16_LE_BOM) -> Charsets.UTF_16LE
        startsWith(bytes, UTF16_BE_BOM) -> Charsets.UTF_16BE
        else -> null
    }

    /** True when [bytes] is well-formed UTF-8 from start to end. */
    fun isValidUtf8(bytes: ByteArray): Boolean = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
        true
    } catch (notUtf8: CharacterCodingException) {
        false
    }

    private fun bomLength(bytes: ByteArray, charset: Charset): Int = when {
        charset == Charsets.UTF_8 && startsWith(bytes, UTF8_BOM) -> UTF8_BOM.size
        charset == Charsets.UTF_16LE && startsWith(bytes, UTF16_LE_BOM) -> UTF16_LE_BOM.size
        charset == Charsets.UTF_16BE && startsWith(bytes, UTF16_BE_BOM) -> UTF16_BE_BOM.size
        else -> 0
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean =
        bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it] }

    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val UTF16_LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val UTF16_BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
}
