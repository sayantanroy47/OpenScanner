// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.test.assertFailsWith

/**
 * The MOBI reader (FR-CNV-011), on byte vectors written out by hand: the PalmDOC LZ77 codes one by one, the trailing entries the
 * extra-data flags name, the header fields, the EXTH records, the refusals, and the picture references. The books are built here
 * from bytes, so nothing depends on a file in the tree.
 */
class MobiBookTest {
    // ---------------------------------------------------------------- PalmDOC LZ77

    @Test
    fun `a literal byte between 0x09 and 0x7F is copied as it is`() {
        assertThat(MobiBook.palmDocDecompress(bytes(0x48, 0x69))).isEqualTo("Hi".toByteArray())
    }

    @Test
    fun `a run of one to eight literal bytes is copied after its count`() {
        assertThat(MobiBook.palmDocDecompress(bytes(0x02, 0x41, 0x42, 0x43))).isEqualTo("ABC".toByteArray())
    }

    @Test
    fun `a run of literal bytes that is cut short is refused`() {
        assertFailsWith<ConversionException> { MobiBook.palmDocDecompress(bytes(0x03, 0x41)) }
    }

    @Test
    fun `a zero byte is copied as a zero byte`() {
        assertThat(MobiBook.palmDocDecompress(bytes(0x41, 0x00, 0x42))).isEqualTo(bytes(0x41, 0x00, 0x42))
    }

    @Test
    fun `a 0x80 to 0xBF pair copies three bytes from three back`() {
        // distance 3 (bits 3..13 of the pair) and length 3 (bits 0..2): 0x8000 | (3 << 3) = 0x8018.
        assertThat(MobiBook.palmDocDecompress(bytes(0x61, 0x62, 0x63, 0x80, 0x18))).isEqualTo("abcabc".toByteArray())
    }

    @Test
    fun `a 0x80 to 0xBF pair may overlap what it writes`() {
        // distance 1 and length 5: 0x8000 | (1 << 3) | 2 = 0x800A. Each copy reads the byte the previous copy wrote.
        assertThat(MobiBook.palmDocDecompress(bytes(0x61, 0x80, 0x0A))).isEqualTo("aaaaaa".toByteArray())
    }

    @Test
    fun `a copy reaching further back than the output is refused`() {
        assertFailsWith<ConversionException> { MobiBook.palmDocDecompress(bytes(0x80, 0x18)) }
    }

    @Test
    fun `a copy whose second byte is missing is refused`() {
        assertFailsWith<ConversionException> { MobiBook.palmDocDecompress(bytes(0x61, 0x80)) }
    }

    @Test
    fun `a 0xC0 to 0xFF byte is a space and the character with its top bit cleared`() {
        assertThat(MobiBook.palmDocDecompress(bytes(0xC1))).isEqualTo(" A".toByteArray())
    }

    @Test
    fun `a 0xC0 to 0xFF byte after text makes a word break`() {
        // "Hi" then 0xE9 (0xE9 xor 0x80 = 0x69, 'i'): " i" after "H".
        assertThat(MobiBook.palmDocDecompress(bytes(0x48, 0xE9))).isEqualTo("H i".toByteArray())
    }

    @Test
    fun `the codes mix in one stream`() {
        // 'a'; a run of two literals "bc"; 0xC4 is a space and 'D'; then a copy of 3 from 3 back. After "abc D" (five bytes),
        // the three bytes three back are "c D", so the output is "abc Dc D".
        val out = MobiBook.palmDocDecompress(bytes(0x61, 0x02, 0x62, 0x63, 0xC4, 0x80, 0x18))
        assertThat(String(out)).isEqualTo("abc Dc D")
    }

    @Test
    fun `an empty input decompresses to nothing`() {
        assertThat(MobiBook.palmDocDecompress(ByteArray(0))).isEmpty()
    }

    // ---------------------------------------------------------------- trailing entries

    @Test
    fun `a record with no extra-data flags is kept whole`() {
        assertThat(MobiBook.stripTrailingEntries(bytes(0x48, 0x69), 0)).isEqualTo(bytes(0x48, 0x69))
    }

    @Test
    fun `a trailing entry is removed with its own size counted in the entry`() {
        // "Hello" then an entry of three bytes: two data bytes and the back-encoded size 3 (0x83).
        val record = "Hello".toByteArray() + bytes(0x58, 0x59, 0x83)
        assertThat(String(MobiBook.stripTrailingEntries(record, 0b10))).isEqualTo("Hello")
    }

    @Test
    fun `the multibyte overlap is removed from the end of the text`() {
        // The last byte of the text holds the overlap in its low two bits: 0x00 means one byte, itself.
        val record = "Hello".toByteArray() + bytes(0x00)
        assertThat(String(MobiBook.stripTrailingEntries(record, 0b1))).isEqualTo("Hello")
    }

    @Test
    fun `the multibyte overlap counts up to four bytes`() {
        // Low bits 3 mean four bytes: the three before the byte and the byte itself.
        val record = "Hello".toByteArray() + bytes(0x41, 0x42, 0x43, 0x03)
        assertThat(String(MobiBook.stripTrailingEntries(record, 0b1))).isEqualTo("Hello")
    }

    @Test
    fun `a trailing entry and the multibyte overlap are both removed, the overlap first from the text's end`() {
        // "Hello", the overlap byte 0x00 (one byte), then the entry "XY" with its size 0x83 (three bytes).
        val record = "Hello".toByteArray() + bytes(0x00) + "XY".toByteArray() + bytes(0x83)
        assertThat(String(MobiBook.stripTrailingEntries(record, 0b11))).isEqualTo("Hello")
    }

    @Test
    fun `a back-encoded size of two bytes is read from the end of the entry`() {
        // An entry of 200 bytes: 198 data bytes, then the size written as two bytes. 200 = 1 * 128 + 72, so the most significant
        // group 1 comes first with its 0x80 flag (0x81), and the least significant group 72 (0x48) closes the entry at the end.
        val entry = ByteArray(198) { 0x41 } + bytes(0x81, 0x48)
        val record = "Hi".toByteArray() + entry
        assertThat(String(MobiBook.stripTrailingEntries(record, 0b10))).isEqualTo("Hi")
    }

    @Test
    fun `a size that runs past the start of the record is refused`() {
        assertFailsWith<ConversionException> { MobiBook.stripTrailingEntries(bytes(0x41, 0x90), 0b10) }
    }

    @Test
    fun `a size of zero is refused`() {
        assertFailsWith<ConversionException> { MobiBook.stripTrailingEntries(bytes(0x41, 0x80), 0b10) }
    }

    // ---------------------------------------------------------------- picture references

    @Test
    fun `a picture tag with a recindex is rewritten to the image address and keeps no other attribute`() {
        val html = """<p><img recindex="2" width="10" height="5"/></p>"""
        assertThat(MobiBook.rewritePictures(html)).isEqualTo("""<p><img src="mobi-image:2"></p>""")
    }

    @Test
    fun `a picture tag without a recindex is left as it is`() {
        val html = """<img src="cover.jpg">"""
        assertThat(MobiBook.rewritePictures(html)).isEqualTo(html)
    }

    @Test
    fun `the recindex attribute is found in either case and with single quotes`() {
        assertThat(MobiBook.rewritePictures("<IMG RECINDEX='7'>")).isEqualTo("""<img src="mobi-image:7">""")
    }

    @Test
    fun `a book's picture addresses resolve to its image records, one based from the first image record`() {
        val book = mobiBook(
            text = listOf("<html><body><img recindex=\"1\"/><img recindex=\"2\"/></body></html>".toByteArray()),
            images = listOf(bytes(0xFF, 0xD8, 0x01), bytes(0x89, 0x50, 0x02)),
        )
        assertThat(book.pictureBytes("mobi-image:1")).isEqualTo(bytes(0xFF, 0xD8, 0x01))
        assertThat(book.pictureBytes("mobi-image:2")).isEqualTo(bytes(0x89, 0x50, 0x02))
        assertThat(book.html).contains("""<img src="mobi-image:1">""")
    }

    @Test
    fun `a picture address out of range, zero, or not an address resolves to nothing`() {
        val book = mobiBook(text = listOf("<p>x</p>".toByteArray()), images = listOf(bytes(0x01)))
        assertThat(book.pictureBytes("mobi-image:0")).isNull()
        assertThat(book.pictureBytes("mobi-image:2")).isNull()
        assertThat(book.pictureBytes("mobi-image:x")).isNull()
        assertThat(book.pictureBytes("https://example.com/a.jpg")).isNull()
    }

    @Test
    fun `a book with no image records has no pictures`() {
        val book = mobiBook(text = listOf("<p>x</p>".toByteArray()), images = emptyList())
        assertThat(book.pictureBytes("mobi-image:1")).isNull()
    }

    // ---------------------------------------------------------------- header, text and metadata

    @Test
    fun `an uncompressed book's text is read in its header's encoding`() {
        val book = mobiBook(text = listOf("<p>café</p>".toByteArray(Charsets.ISO_8859_1)), encoding = 1252)
        assertThat(book.html).contains("<p>café</p>")
    }

    @Test
    fun `a UTF-8 book's text is read as UTF-8`() {
        val book = mobiBook(text = listOf("<p>café 中</p>".toByteArray(Charsets.UTF_8)), encoding = 65001)
        assertThat(book.html).contains("<p>café 中</p>")
    }

    @Test
    fun `a PalmDOC-compressed book is decompressed record by record`() {
        // Record 1 holds "abcabc" as "abc" then a copy of 3 from 3 back; record 2 holds "Hi".
        val book = mobiBook(
            text = listOf(bytes(0x61, 0x62, 0x63, 0x80, 0x18), bytes(0x48, 0x69)),
            compression = 2,
        )
        assertThat(book.html).isEqualTo("abcabcHi")
    }

    @Test
    fun `the trailing entries named by the header are removed from each text record before it is decompressed`() {
        // Record 1: "Hello" then one trailing entry "XY" + 0x83 (flag bit 1).
        val record = "Hello".toByteArray() + bytes(0x58, 0x59, 0x83)
        val book = mobiBook(text = listOf(record), extraFlags = 0b10)
        assertThat(book.html).isEqualTo("Hello")
    }

    @Test
    fun `the title is the header's full name, and an EXTH updated title overrides it`() {
        val plain = mobiBook(text = listOf("<p>x</p>".toByteArray()), fullName = "Full Name")
        assertThat(plain.title).isEqualTo("Full Name")
        val withExth = mobiBook(
            text = listOf("<p>x</p>".toByteArray()),
            fullName = "Full Name",
            exth = listOf(503 to "Updated".toByteArray()),
        )
        assertThat(withExth.title).isEqualTo("Updated")
    }

    @Test
    fun `the author is EXTH record 100`() {
        val book = mobiBook(text = listOf("<p>x</p>".toByteArray()), exth = listOf(100 to "Ada Lovelace".toByteArray()))
        assertThat(book.author).isEqualTo("Ada Lovelace")
    }

    @Test
    fun `a book with no EXTH records and no full name has no title or author`() {
        val book = mobiBook(text = listOf("<p>x</p>".toByteArray()))
        assertThat(book.title).isNull()
        assertThat(book.author).isNull()
    }

    @Test
    fun `a book's chapters are its text cut at the page breaks, blank ones left out`() {
        val book = mobiBook(
            text = listOf("<html><body>One<mbp:pagebreak/>Two<mbp:pagebreak>  <mbp:pagebreak/>Three</body></html>".toByteArray()),
        )
        assertThat(book.chapters).containsExactly("<html><body>One", "Two", "Three</body></html>").inOrder()
    }

    @Test
    fun `the head of the document is not part of the text`() {
        val book = mobiBook(text = listOf("<html><head><title>T</title></head><body>Body</body></html>".toByteArray()))
        assertThat(book.html).doesNotContain("<title>")
        assertThat(book.html).contains("Body")
    }

    @Test
    fun `the text of several records is joined in order`() {
        val book = mobiBook(text = listOf("<p>one</p>".toByteArray(), "<p>two</p>".toByteArray()))
        assertThat(book.html).isEqualTo("<p>one</p><p>two</p>")
    }

    // ---------------------------------------------------------------- refusals

    @Test
    fun `an encrypted book is refused and never decrypted`() {
        val failure = assertFailsWith<ConversionException> {
            MobiBook.open(mobiFile(text = listOf("<p>x</p>".toByteArray()), encryption = 2))
        }
        assertThat(failure.failure).isEqualTo(ConversionFailure.ENCRYPTED_FILE)
    }

    @Test
    fun `an old-style encrypted book is refused too`() {
        val failure = assertFailsWith<ConversionException> {
            MobiBook.open(mobiFile(text = listOf("<p>x</p>".toByteArray()), encryption = 1))
        }
        assertThat(failure.failure).isEqualTo(ConversionFailure.ENCRYPTED_FILE)
    }

    @Test
    fun `a Huffman and CDIC book is refused as an unsupported compression`() {
        val failure = assertFailsWith<ConversionException> {
            MobiBook.open(mobiFile(text = listOf("<p>x</p>".toByteArray()), compression = 17480))
        }
        assertThat(failure.failure).isEqualTo(ConversionFailure.UNSUPPORTED_COMPRESSION)
    }

    @Test
    fun `a file that is not a MOBI book is unreadable`() {
        val failure = assertFailsWith<ConversionException> { MobiBook.open(ByteArray(300) { 0x41 }) }
        assertThat(failure.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    @Test
    fun `a file too short for its own record table is unreadable`() {
        val failure = assertFailsWith<ConversionException> { MobiBook.open(ByteArray(40)) }
        assertThat(failure.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    @Test
    fun `a file whose record offsets run backwards is unreadable`() {
        val file = mobiFile(text = listOf("<p>x</p>".toByteArray()))
        // Record 1's offset (at 78 + 8) is set to 0, which is before record 0.
        file.fill(0, 78 + 8, 78 + 12)
        val failure = assertFailsWith<ConversionException> { MobiBook.open(file) }
        assertThat(failure.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    // ---------------------------------------------------------------- building a book from bytes

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun mobiBook(
        text: List<ByteArray>,
        images: List<ByteArray> = emptyList(),
        compression: Int = 1,
        encoding: Int = 65001,
        extraFlags: Int = 0,
        fullName: String = "",
        exth: List<Pair<Int, ByteArray>> = emptyList(),
    ): MobiBook = MobiBook.open(
        mobiFile(text, images, compression, 0, encoding, extraFlags, fullName, exth),
    )

    /**
     * A PalmDB file: the database header, the record list, then record 0 (PalmDOC header, MOBI header, EXTH, full name), the text
     * records and the image records. Only the fields the reader uses are set.
     */
    private fun mobiFile(
        text: List<ByteArray> = emptyList(),
        images: List<ByteArray> = emptyList(),
        compression: Int = 1,
        encryption: Int = 0,
        encoding: Int = 65001,
        extraFlags: Int = 0,
        fullName: String = "",
        exth: List<Pair<Int, ByteArray>> = emptyList(),
    ): ByteArray {
        val exthBlock = if (exth.isEmpty()) {
            ByteArray(0)
        } else {
            val records = exth.fold(ByteArray(0)) { acc, (type, data) ->
                acc + u32(type) + u32(8 + data.size) + data
            }
            "EXTH".toByteArray() + u32(12 + records.size) + u32(exth.size) + records
        }
        val fullNameBytes = fullName.toByteArray(Charsets.UTF_8)
        val headerLength = HEADER_LENGTH
        val record0Size = MOBI_START + headerLength + exthBlock.size + fullNameBytes.size
        val record0 = ByteArray(record0Size)
        put16(record0, 0, compression)
        put32(record0, 4, text.sumOf { it.size })
        put16(record0, 8, text.size)
        put16(record0, 10, 4096)
        put16(record0, 12, encryption)
        "MOBI".toByteArray().copyInto(record0, MOBI_START)
        put32(record0, MOBI_START + 4, headerLength)
        put32(record0, 0x1C, encoding)
        val fullNameOffset = MOBI_START + headerLength + exthBlock.size
        put32(record0, 0x54, if (fullNameBytes.isEmpty()) 0 else fullNameOffset)
        put32(record0, 0x58, fullNameBytes.size)
        put32(record0, 0x6C, if (images.isEmpty()) -1 else 1 + text.size)
        put32(record0, 0x80, if (exth.isEmpty()) 0 else EXTH_FLAG)
        put16(record0, 0xF2, extraFlags)
        exthBlock.copyInto(record0, MOBI_START + headerLength)
        fullNameBytes.copyInto(record0, fullNameOffset)

        val records = listOf(record0) + text + images
        val recordCount = records.size
        val listEnd = PALM_LIST + 8 * recordCount + 2
        val starts = IntArray(recordCount)
        var position = listEnd
        for (i in records.indices) {
            starts[i] = position
            position += records[i].size
        }
        val file = ByteArray(position)
        "BOOK".toByteArray().copyInto(file, 60)
        "MOBI".toByteArray().copyInto(file, 64)
        put16(file, 76, recordCount)
        for (i in records.indices) {
            put32(file, PALM_LIST + 8 * i, starts[i])
        }
        for (i in records.indices) {
            records[i].copyInto(file, starts[i])
        }
        return file
    }

    private fun u32(value: Int): ByteArray = byteArrayOf(
        (value ushr 24).toByte(),
        (value ushr 16).toByte(),
        (value ushr 8).toByte(),
        value.toByte(),
    )

    private fun put16(target: ByteArray, at: Int, value: Int) {
        target[at] = (value ushr 8).toByte()
        target[at + 1] = value.toByte()
    }

    private fun put32(target: ByteArray, at: Int, value: Int) {
        put16(target, at, value ushr 16)
        put16(target, at + 2, value and 0xFFFF)
    }

    private companion object {
        const val PALM_LIST = 78
        const val MOBI_START = 16
        const val HEADER_LENGTH = 0xE8
        const val EXTH_FLAG = 0x40
    }
}
