// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A reader for the TIFF files [TiffWriter] makes, written for the tests and no more than they need: it follows the directory
 * chain, reads the tags the writer uses, and decodes the three compressions. It is a second implementation of the format, so a
 * round trip through it is evidence that the writer's bytes mean what the writer intended.
 */
internal object MinimalTiffReader {
    class Page(
        val width: Int,
        val height: Int,
        val dpi: Int,
        val compression: Int,
        val photometric: Int,
        val samplesPerPixel: Int,
        val bitsPerSample: IntArray,
        val rowsPerStrip: Int,
        val stripCount: Int,
        /** The decoded samples: packed bits for a bilevel page (1 white), three bytes a pixel for an RGB page. */
        val pixels: ByteArray,
    )

    fun read(bytes: ByteArray): List<Page> {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        check(bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte()) { "not a little-endian TIFF" }
        check(buffer.getShort(2).toInt() == 42) { "not a TIFF: the magic number is wrong" }
        var directory = unsigned(buffer.getInt(4))
        val pages = ArrayList<Page>()
        while (directory != 0L) {
            pages += readPage(buffer, directory.toInt())
            directory = unsigned(buffer.getInt(directory.toInt() + 2 + entryCount(buffer, directory.toInt()) * ENTRY_SIZE))
        }
        return pages
    }

    private fun readPage(buffer: ByteBuffer, at: Int): Page {
        val tags = HashMap<Int, Pair<Int, LongArray>>()
        val count = entryCount(buffer, at)
        for (index in 0 until count) {
            val base = at + 2 + index * ENTRY_SIZE
            val tag = buffer.getShort(base).toInt() and 0xFFFF
            val type = buffer.getShort(base + 2).toInt() and 0xFFFF
            val items = unsigned(buffer.getInt(base + 4)).toInt()
            tags[tag] = type to values(buffer, type, items, base + 8)
        }
        fun single(tag: Int): Long = tags.getValue(tag).second[0]
        val width = single(TAG_IMAGE_WIDTH).toInt()
        val height = single(TAG_IMAGE_LENGTH).toInt()
        val compression = single(TAG_COMPRESSION).toInt()
        val photometric = single(TAG_PHOTOMETRIC).toInt()
        val samples = single(TAG_SAMPLES_PER_PIXEL).toInt()
        val bits = tags.getValue(TAG_BITS_PER_SAMPLE).second.map { it.toInt() }.toIntArray()
        val rowsPerStrip = single(TAG_ROWS_PER_STRIP).toInt()
        val offsets = tags.getValue(TAG_STRIP_OFFSETS).second
        val counts = tags.getValue(TAG_STRIP_BYTE_COUNTS).second
        val dpi = (tags.getValue(TAG_X_RESOLUTION).second[0]).toInt()
        val rowBytes = if (samples == 3) width * 3 else (width + 7) / 8

        val out = ByteArrayOutputStream()
        var rowsDone = 0
        for (strip in offsets.indices) {
            val rows = minOf(rowsPerStrip, height - rowsDone)
            val raw = buffer.array().copyOfRange(offsets[strip].toInt(), (offsets[strip] + counts[strip]).toInt())
            val decoded = when (compression) {
                1 -> raw
                5 -> TestLzwDecoder.decode(raw)
                4 -> TestG4Decoder.decode(raw, width, rows)
                else -> error("compression $compression is not one the writer makes")
            }
            check(decoded.size == rows * rowBytes) { "strip $strip decoded to ${decoded.size} bytes, expected ${rows * rowBytes}" }
            out.write(decoded)
            rowsDone += rows
        }
        check(rowsDone == height) { "the strips hold $rowsDone rows of $height" }
        return Page(
            width = width,
            height = height,
            dpi = dpi,
            compression = compression,
            photometric = photometric,
            samplesPerPixel = samples,
            bitsPerSample = bits,
            rowsPerStrip = rowsPerStrip,
            stripCount = offsets.size,
            pixels = out.toByteArray(),
        )
    }

    private fun entryCount(buffer: ByteBuffer, at: Int): Int = buffer.getShort(at).toInt() and 0xFFFF

    /** The values of an entry, as longs. A RATIONAL is returned as its numerator and then its denominator. */
    private fun values(buffer: ByteBuffer, type: Int, items: Int, field: Int): LongArray {
        val size = when (type) {
            SHORT -> 2
            LONG -> 4
            RATIONAL -> 8
            else -> error("unsupported TIFF type $type")
        }
        val start = if (items * size <= 4) field else unsigned(buffer.getInt(field)).toInt()
        return LongArray(if (type == RATIONAL) 2 else items) { index ->
            when (type) {
                SHORT -> (buffer.getShort(start + index * 2).toInt() and 0xFFFF).toLong()
                LONG -> unsigned(buffer.getInt(start + index * 4))
                else -> unsigned(buffer.getInt(start + index * 4))
            }
        }
    }

    private fun unsigned(value: Int): Long = value.toLong() and 0xFFFFFFFFL

    private const val ENTRY_SIZE = 12
    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    const val TAG_IMAGE_WIDTH = 256
    const val TAG_IMAGE_LENGTH = 257
    const val TAG_BITS_PER_SAMPLE = 258
    const val TAG_COMPRESSION = 259
    const val TAG_PHOTOMETRIC = 262
    const val TAG_STRIP_OFFSETS = 273
    const val TAG_SAMPLES_PER_PIXEL = 277
    const val TAG_ROWS_PER_STRIP = 278
    const val TAG_STRIP_BYTE_COUNTS = 279
    const val TAG_X_RESOLUTION = 282
}

/** Reads bits most significant first, the order TIFF's LZW and CCITT codes are packed in. */
internal class TestBitReader(private val data: ByteArray) {
    private var bitPosition = 0L

    /** The next [bits] bits as an unsigned number. Throws when the data ends first. */
    fun read(bits: Int): Int {
        var value = 0
        repeat(bits) {
            val byteIndex = (bitPosition ushr 3).toInt()
            check(byteIndex < data.size) { "the data ends at bit ${data.size * 8}" }
            val bit = (data[byteIndex].toInt() ushr (7 - (bitPosition and 7).toInt())) and 1
            value = (value shl 1) or bit
            bitPosition++
        }
        return value
    }

    fun bitsLeft(): Long = data.size * 8L - bitPosition
}

/**
 * LZW as TIFF 6.0 reads it, written from the specification rather than from the encoder: codes are 9 bits until the table
 * holds 511 entries, then 10, and so on, with the early change applied on the decoder's side. A strip begins with Clear.
 */
internal object TestLzwDecoder {
    fun decode(data: ByteArray): ByteArray {
        val reader = TestBitReader(data)
        val out = ByteArrayOutputStream()
        val table = ArrayList<ByteArray>()
        fun reset() {
            table.clear()
            for (value in 0 until 256) table += byteArrayOf(value.toByte())
            table += ByteArray(0) // 256, Clear
            table += ByteArray(0) // 257, End of information
        }
        reset()
        var width = 9
        var previous: ByteArray? = null
        while (true) {
            val code = reader.read(width)
            if (code == 257) break
            if (code == 256) {
                reset()
                width = 9
                previous = null
                continue
            }
            val entry: ByteArray = when {
                code < table.size -> table[code]
                code == table.size && previous != null -> previous + previous[0]
                else -> error("LZW code $code is outside the table of ${table.size}")
            }
            out.write(entry)
            val before = previous
            if (before != null && table.size < 4096) {
                table += before + entry[0]
                // Early change: the width grows when the table would need the next code width one entry early.
                if (table.size > (1 shl width) - 2 && width < 12) width++
            }
            previous = entry
        }
        return out.toByteArray()
    }
}

/**
 * CCITT Group 4 as T.6 defines it, decoding rows against the row above. The code tables are the shared ones; the modes and the
 * changing-element search are written here from the standard.
 */
internal object TestG4Decoder {
    private val whiteRuns: Map<Long, Int> by lazy { runs(CcittCodes.WHITE) }
    private val blackRuns: Map<Long, Int> by lazy { runs(CcittCodes.BLACK) }

    fun decode(data: ByteArray, columns: Int, rows: Int): ByteArray {
        val reader = TestBitReader(data)
        val stride = (columns + 7) / 8
        val out = ByteArray(stride * rows)
        var reference = IntArray(columns)
        for (row in 0 until rows) {
            val current = IntArray(columns)
            var a0 = -1
            var color = 0
            while (a0 < columns) {
                val b1 = changeAfter(reference, a0, color xor 1, columns)
                val b2 = changeAfter(reference, b1, null, columns)
                val mode = readMode(reader)
                when {
                    mode == PASS -> {
                        fill(current, maxOf(a0, 0), b2, color)
                        a0 = b2
                    }

                    mode == HORIZONTAL -> {
                        val start = maxOf(a0, 0)
                        val first = readRun(reader, color)
                        val second = readRun(reader, color xor 1)
                        fill(current, start, start + first, color)
                        fill(current, start + first, start + first + second, color xor 1)
                        a0 = start + first + second
                    }

                    else -> {
                        val a1 = b1 + (mode - VERTICAL_BASE)
                        fill(current, maxOf(a0, 0), a1, color)
                        a0 = a1
                        color = color xor 1
                    }
                }
            }
            for (x in 0 until columns) {
                if (current[x] == 0) {
                    val at = row * stride + (x ushr 3)
                    out[at] = (out[at].toInt() or (0x80 ushr (x and 7))).toByte()
                }
            }
            reference = current
        }
        return out
    }

    private const val PASS = 1
    private const val HORIZONTAL = 2

    /** A vertical mode of offset d is returned as `VERTICAL_BASE + d`, which keeps it apart from the other two. */
    private const val VERTICAL_BASE = 100

    /**
     * Reads a mode. The code is read bit by bit: the number of zeros before the first one tells the mode, and for a vertical mode
     * the bit after that tells the side. T.4 table 4: a 1 there is VR (a1 to the right of b1, a1 = b1 + n), a 0 is VL
     * (a1 = b1 - n). So 011 is VR1, 010 is VL1, 0000011 is VR3 and 0000010 is VL3.
     */
    private fun readMode(reader: TestBitReader): Int {
        var zeros = 0
        while (reader.read(1) == 0) zeros++
        return when (zeros) {
            0 -> VERTICAL_BASE
            1 -> VERTICAL_BASE + if (reader.read(1) == 1) 1 else -1
            2 -> HORIZONTAL
            3 -> PASS
            4 -> VERTICAL_BASE + if (reader.read(1) == 1) 2 else -2
            5 -> VERTICAL_BASE + if (reader.read(1) == 1) 3 else -3
            else -> error("an end-of-line code or an extension where a mode was expected")
        }
    }

    /** One run as the sum of its make-up and termination codes, read with [color]'s table. */
    private fun readRun(reader: TestBitReader, color: Int): Int {
        val table = if (color == 0) whiteRuns else blackRuns
        var total = 0
        while (true) {
            var length = 0
            var code = 0L
            while (true) {
                code = (code shl 1) or reader.read(1).toLong()
                length++
                check(length <= MAX_CODE_BITS) { "no run code matches the bits read" }
                val value = table[(length.toLong() shl 32) or code]
                if (value != null) {
                    total += value
                    if (value < 64) return total
                    break
                }
            }
        }
    }

    /** The first pixel after [from] that differs from the pixel before it and has colour [color], or [columns] when none does. */
    private fun changeAfter(line: IntArray, from: Int, color: Int?, columns: Int): Int {
        var x = maxOf(from + 1, 0)
        while (x < columns) {
            val previous = if (x == 0) 0 else line[x - 1]
            if (line[x] != previous && (color == null || line[x] == color)) return x
            x++
        }
        return columns
    }

    private fun fill(line: IntArray, from: Int, to: Int, color: Int) {
        for (x in from until minOf(to, line.size)) line[x] = color
    }

    private fun runs(codes: CcittCodes.RunCodes): Map<Long, Int> {
        val map = HashMap<Long, Int>()
        codes.termination.forEachIndexed { value, code -> map[(code.bits.toLong() shl 32) or code.code.toLong()] = value }
        codes.makeup.forEachIndexed { multiple, code ->
            if (multiple > 0) map[(code.bits.toLong() shl 32) or code.code.toLong()] = multiple * 64
        }
        return map
    }

    private const val MAX_CODE_BITS = 13
}
