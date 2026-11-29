// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.model.replaceEach
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

/**
 * A DRM-free MOBI, AZW or PRC book, read from its bytes (FR-CNV-011). Nothing here uses MuPDF: the file is a Palm database whose
 * first record holds the PalmDOC header, the MOBI header and the EXTH records, and whose following records hold the text and then
 * the pictures.
 *
 * What is read:
 * - the text records, decompressed when the book is PalmDOC-compressed (LZ77) and stored as they are when it is not, with the
 *   trailing entries the header's extra-data flags name removed from each record first;
 * - the text's encoding (Windows-1252 or UTF-8, as the header names it);
 * - the title (the EXTH "updated title", else the header's full name) and the author (EXTH 100);
 * - the pictures: a picture reference `recindex="N"` is the N-th record from the first image record, 1-based, and is rewritten to a
 *   [IMAGE_SCHEME] address that [pictureBytes] answers.
 *
 * What is refused, with a [ConversionException]: an encrypted book ([ConversionFailure.ENCRYPTED_FILE], never decrypted), a book in
 * the Huffman and CDIC compression ([ConversionFailure.UNSUPPORTED_COMPRESSION]), and anything that is not a MOBI file or is cut short
 * ([ConversionFailure.UNREADABLE_FILE]).
 *
 * The text's `<mbp:pagebreak>` tags are chapter breaks: [chapters] is the text cut at them, in order.
 */
class MobiBook private constructor(
    /** The title of the book, or null when it names none. */
    val title: String?,
    /** The author named by the EXTH records, or null. */
    val author: String?,
    /** The text of the book as HTML, with every picture reference rewritten to a [IMAGE_SCHEME] address. */
    val html: String,
    private val fileBytes: ByteArray,
    private val recordStarts: IntArray,
    private val firstImageRecord: Int,
) {
    /** The text cut at its chapter breaks, in reading order. Blank chapters are left out. */
    val chapters: List<String>
        get() = html.split(PAGE_BREAK).filter { it.isNotBlank() }

    /**
     * The bytes of the picture [src] names, when [src] is a [IMAGE_SCHEME] address of a picture the book has; null otherwise. The
     * bytes are whatever the record holds (a JPEG, a PNG, a GIF); decoding them is the caller's.
     */
    fun pictureBytes(src: String): ByteArray? {
        if (!src.startsWith(IMAGE_SCHEME) || firstImageRecord < 0) return null
        val number = src.removePrefix(IMAGE_SCHEME).toIntOrNull() ?: return null
        if (number < 1) return null
        val index = firstImageRecord + number - 1
        if (index >= recordStarts.size) return null
        val start = recordStarts[index]
        val end = if (index + 1 < recordStarts.size) recordStarts[index + 1] else fileBytes.size
        return if (end >= start) fileBytes.copyOfRange(start, end) else null
    }

    companion object {
        /** The address a picture reference is rewritten to. The number after the colon is the picture's 1-based `recindex`. */
        const val IMAGE_SCHEME = "mobi-image:"

        /** A `<mbp:pagebreak>` tag, which the book uses between chapters. */
        private val PAGE_BREAK = Regex("""<mbp:pagebreak\b[^>]*>""", RegexOption.IGNORE_CASE)

        private val IMAGE_TAG = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val RECINDEX = Regex("""recindex\s*=\s*["']?(\d+)["']?""", RegexOption.IGNORE_CASE)
        private val HEAD = Regex("""<head\b.*?</head>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

        private const val PALM_RECORD_COUNT = 76
        private const val PALM_RECORD_LIST = 78
        private const val MOBI_OFFSET = 16
        private const val COMPRESSION_NONE = 1
        private const val COMPRESSION_PALMDOC = 2
        private const val EXTH_FLAG = 0x40
        private const val ENCODING_UTF8 = 65001
        private const val EXTH_AUTHOR = 100
        private const val EXTH_UPDATED_TITLE = 503

        /**
         * The most text a book may unpack to. A PalmDOC copy code repeats up to ten bytes from two, so a file held to the 30 MB
         * limit could otherwise unpack to several times that, and a book of this size is far larger than any real one.
         */
        private const val MAX_TEXT_BYTES = 32 * 1024 * 1024

        /**
         * Reads the book in [bytes]. Throws [ConversionException] for an encrypted book, an unsupported compression, or bytes that are
         * not a readable MOBI file.
         */
        fun open(bytes: ByteArray): MobiBook {
            try {
                return parse(bytes)
            } catch (failure: ConversionException) {
                throw failure
            } catch (failure: RuntimeException) {
                throw ConversionException(ConversionFailure.UNREADABLE_FILE, failure)
            }
        }

        private fun parse(file: ByteArray): MobiBook {
            val recordCount = u16(file, PALM_RECORD_COUNT)
            if (recordCount < 2 || PALM_RECORD_LIST + 8 * recordCount > file.size) unreadable()
            val starts = IntArray(recordCount) { u32(file, PALM_RECORD_LIST + 8 * it) }
            for (i in starts.indices) {
                if (starts[i] < 0 || starts[i] > file.size || (i > 0 && starts[i] < starts[i - 1])) unreadable()
            }
            val record0 = file.copyOfRange(starts[0], recordEnd(starts, 0, file.size))
            if (record0.size < MOBI_OFFSET + 8 || text(record0, MOBI_OFFSET, 4) != "MOBI") unreadable()
            if (u16(record0, 12) != 0) throw ConversionException(ConversionFailure.ENCRYPTED_FILE)
            val compression = u16(record0, 0)
            if (compression != COMPRESSION_NONE && compression != COMPRESSION_PALMDOC) {
                throw ConversionException(ConversionFailure.UNSUPPORTED_COMPRESSION)
            }
            val textRecords = u16(record0, 8)
            val headerLength = u32(record0, 0x14)
            val charset = charsetOf(u32(record0, 0x1C))
            val extraFlags = if (MOBI_OFFSET + headerLength >= 0xF4) u16(record0, 0xF2) else 0
            val firstImage = u32(record0, 0x6C).let { if (it in 1 until recordCount) it else -1 }
            val exth = if ((u32(record0, 0x80) and EXTH_FLAG) != 0) {
                exthValues(record0, MOBI_OFFSET + headerLength, charset)
            } else {
                emptyMap()
            }
            val fullTitle = textAt(record0, u32(record0, 0x54), u32(record0, 0x58), charset)
            val title = exth[EXTH_UPDATED_TITLE] ?: fullTitle
            val author = exth[EXTH_AUTHOR]

            val text = ByteArrayOutputStream()
            for (index in 1..minOf(textRecords, recordCount - 1)) {
                val raw = file.copyOfRange(starts[index], recordEnd(starts, index, file.size))
                val trimmed = stripTrailingEntries(raw, extraFlags)
                // The budget left is passed down, so a copy code cannot unpack past the cap before the record is looked at.
                val piece = if (compression == COMPRESSION_PALMDOC) palmDocDecompress(trimmed, MAX_TEXT_BYTES - text.size()) else trimmed
                if (text.size() + piece.size > MAX_TEXT_BYTES) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
                text.write(piece)
            }
            val html = rewritePictures(withoutHead(String(text.toByteArray(), charset)))
            return MobiBook(title, author, html, file, starts, firstImage)
        }

        private fun recordEnd(starts: IntArray, index: Int, fileSize: Int): Int =
            if (index + 1 < starts.size) starts[index + 1] else fileSize

        private fun charsetOf(code: Int): Charset =
            if (code == ENCODING_UTF8) Charsets.UTF_8 else Charset.forName("windows-1252")

        /** Every picture tag that names a `recindex` points at [IMAGE_SCHEME]; its other attributes are dropped. */
        internal fun rewritePictures(html: String): String = IMAGE_TAG.replaceEach(html) { match ->
            val number = RECINDEX.find(match.value)?.let { it.groupValues[1] }
            if (number == null) match.value else "<img src=\"$IMAGE_SCHEME$number\">"
        }

        private fun withoutHead(html: String): String = HEAD.replace(html, "")

        /** The EXTH records of the header at [start]: the first value of each type, as text in [charset]. Empty when there are none. */
        private fun exthValues(record0: ByteArray, start: Int, charset: Charset): Map<Int, String> {
            if (start < 0 || start + 12 > record0.size || text(record0, start, 4) != "EXTH") return emptyMap()
            val count = u32(record0, start + 8)
            val values = HashMap<Int, String>()
            var at = start + 12
            var remaining = count
            while (remaining > 0) {
                remaining--
                if (at + 8 > record0.size) break
                val type = u32(record0, at)
                val length = u32(record0, at + 4)
                if (length < 8 || at + length > record0.size) break
                if (type !in values) values[type] = String(record0, at + 8, length - 8, charset).trim()
                at += length
            }
            return values.filterValues { it.isNotEmpty() }
        }

        private fun textAt(record0: ByteArray, offset: Int, length: Int, charset: Charset): String? {
            if (offset <= 0 || length <= 0 || offset + length > record0.size) return null
            return String(record0, offset, length, charset).trim().ifEmpty { null }
        }

        /**
         * The record without its trailing entries. The extra-data flags name them: bits 1 to 15 each give one entry, whose size is a
         * backward-encoded number at the end of the entry (the size counts the entry itself); bit 0 is the multibyte overlap, the low
         * two bits of the last byte giving its length. The entries are removed from the end, in bit order.
         */
        internal fun stripTrailingEntries(record: ByteArray, flags: Int): ByteArray {
            var end = record.size
            for (bit in 1..15) {
                if (((flags shr bit) and 1) != 0) end -= backwardSize(record, end)
            }
            if ((flags and 1) != 0 && end > 0) end -= (record[end - 1].toInt() and 3) + 1
            if (end < 0) unreadable()
            return record.copyOfRange(0, end)
        }

        /** The size of the trailing entry that ends at [end]: seven bits a byte, read backwards, the byte that starts it marked 0x80. */
        private fun backwardSize(record: ByteArray, end: Int): Int {
            var value = 0
            var shift = 0
            var position = end - 1
            while (true) {
                if (position < 0 || shift > 28) unreadable()
                val byte = record[position].toInt() and 0xFF
                value = value or ((byte and 0x7F) shl shift)
                shift += 7
                position--
                if ((byte and 0x80) != 0) break
            }
            if (value <= 0 || value > end) unreadable()
            return value
        }

        /**
         * PalmDOC LZ77, the compression of most MOBI text. A byte 0x01 to 0x08 is followed by that many literal bytes; 0x09 to 0x7F is a
         * literal; 0x80 to 0xBF with the byte after it is a copy of 3 to 10 bytes from 1 to 2047 bytes back; 0xC0 to 0xFF is a space and
         * the character with its top bit cleared; 0x00 is a zero byte.
         */
        internal fun palmDocDecompress(input: ByteArray, limit: Int = MAX_TEXT_BYTES): ByteArray {
            val out = Growable(input.size * 2, limit)
            var i = 0
            while (i < input.size) {
                val code = input[i++].toInt() and 0xFF
                when (code) {
                    0 -> {
                        out.add(0)
                    }

                    in 1..8 -> {
                        if (i + code > input.size) unreadable()
                        repeat(code) { out.add(input[i++].toInt()) }
                    }

                    in 9..0x7F -> {
                        out.add(code)
                    }

                    in 0x80..0xBF -> {
                        if (i >= input.size) unreadable()
                        val pair = (code shl 8) or (input[i++].toInt() and 0xFF)
                        val distance = (pair shr 3) and 0x7FF
                        val length = (pair and 7) + 3
                        if (distance == 0 || distance > out.size) unreadable()
                        repeat(length) { out.add(out[out.size - distance]) }
                    }

                    else -> {
                        out.add(0x20)
                        out.add(code xor 0x80)
                    }
                }
            }
            return out.toByteArray()
        }

        private fun text(bytes: ByteArray, offset: Int, length: Int): String {
            if (offset < 0 || offset + length > bytes.size) unreadable()
            return String(bytes, offset, length, Charsets.ISO_8859_1)
        }

        private fun u16(bytes: ByteArray, at: Int): Int {
            if (at < 0 || at + 2 > bytes.size) unreadable()
            return ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
        }

        private fun u32(bytes: ByteArray, at: Int): Int {
            if (at < 0 || at + 4 > bytes.size) unreadable()
            return (u16(bytes, at) shl 16) or u16(bytes, at + 2)
        }

        private fun unreadable(): Nothing = throw ConversionException(ConversionFailure.UNREADABLE_FILE)
    }

    /**
     * A byte buffer that grows, so an LZ77 copy can read back what was written. It refuses to hold more than [limit] bytes, so a
     * book that unpacks past the cap is stopped while it is unpacking rather than after it has filled the heap.
     */
    private class Growable(capacity: Int, private val limit: Int) {
        private var bytes = ByteArray(maxOf(capacity, 16))
        var size = 0
            private set

        fun add(value: Int) {
            if (size >= limit) throw ConversionException(ConversionFailure.ARCHIVE_TOO_LARGE)
            if (size == bytes.size) bytes = bytes.copyOf(minOf(bytes.size * 2, limit))
            bytes[size++] = value.toByte()
        }

        operator fun get(index: Int): Int = bytes[index].toInt()

        fun toByteArray(): ByteArray = bytes.copyOf(size)
    }
}
