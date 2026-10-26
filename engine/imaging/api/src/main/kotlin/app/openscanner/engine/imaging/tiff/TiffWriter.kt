// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * Writes a baseline TIFF 6.0 file, one page at a time (FR-CNV-013).
 *
 * The file is little-endian. Each page is laid out as its picture data in strips, then the values that do not fit in a
 * directory entry, then the directory itself. The directory of the page before is pointed at the new one, so the file is
 * complete after every [addPage] and nothing waits for a final pass. Pages are kept in the order they are added.
 *
 * Every page carries its resolution, and its strips are self-contained: an LZW strip starts with a Clear code, and a CCITT
 * Group 4 page is one strip that starts from the imaginary white line, so a reader can start at any strip.
 */
class TiffWriter(private val sink: TiffSink) {
    /** Built on the first LZW page: its tables are 8 MB, and a fax export of Group 4 pages never needs them. */
    private val lzw by lazy { LzwEncoder() }
    private val g4 = CcittG4Encoder()

    /** Where the pointer to the next directory goes. The first directory is pointed at from the file header. */
    private var nextDirectoryPointer: Long = FIRST_DIRECTORY_POINTER

    /** How many pages have been written. */
    var pageCount: Int = 0
        private set

    init {
        require(sink.position == 0L) { "a TIFF is written from the start of its sink, which is at ${sink.position}" }
        // "II" marks little-endian, 42 is the TIFF magic, and the first directory's offset is filled in by the first page.
        sink.write(byteArrayOf(LITTLE_ENDIAN_MARK, LITTLE_ENDIAN_MARK, MAGIC.toByte(), 0, 0, 0, 0, 0))
    }

    /**
     * Writes [page] compressed as [compression]. CCITT Group 4 is for bilevel pages; a colour page is written as [TiffCompression.LZW]
     * or [TiffCompression.NONE].
     */
    fun addPage(page: TiffPage, compression: TiffCompression) {
        require(!(compression == TiffCompression.CCITT_G4 && page !is TiffBilevelPage)) {
            "CCITT Group 4 needs a bilevel page"
        }
        val strips = encodeStrips(page, compression)
        val rowsInStrip = if (compression == TiffCompression.CCITT_G4) page.height else rowsPerStrip(page)

        val stripOffsets = LongArray(strips.size)
        val stripCounts = LongArray(strips.size)
        for (index in strips.indices) {
            stripOffsets[index] = sink.position
            stripCounts[index] = strips[index].size.toLong()
            sink.write(strips[index])
        }
        alignToWord()

        val entries = ArrayList<Entry>(16)
        entries += Entry(TAG_IMAGE_WIDTH, LONG, longs(page.width.toLong()))
        entries += Entry(TAG_IMAGE_LENGTH, LONG, longs(page.height.toLong()))
        if (page is TiffRgbPage) {
            entries += Entry(TAG_BITS_PER_SAMPLE, SHORT, shorts(8, 8, 8))
        } else {
            entries += Entry(TAG_BITS_PER_SAMPLE, SHORT, shorts(1))
        }
        entries += Entry(TAG_COMPRESSION, SHORT, shorts(compression.tag))
        entries += Entry(TAG_PHOTOMETRIC, SHORT, shorts(photometricOf(page, compression)))
        entries += Entry(TAG_STRIP_OFFSETS, LONG, longs(*stripOffsets))
        entries += Entry(TAG_SAMPLES_PER_PIXEL, SHORT, shorts(if (page is TiffRgbPage) 3 else 1))
        entries += Entry(TAG_ROWS_PER_STRIP, LONG, longs(rowsInStrip.toLong()))
        entries += Entry(TAG_STRIP_BYTE_COUNTS, LONG, longs(*stripCounts))
        entries += Entry(TAG_X_RESOLUTION, RATIONAL, rational(page.dpi.toLong(), 1))
        entries += Entry(TAG_Y_RESOLUTION, RATIONAL, rational(page.dpi.toLong(), 1))
        entries += Entry(TAG_PLANAR_CONFIGURATION, SHORT, shorts(1))
        if (compression == TiffCompression.CCITT_G4) entries += Entry(TAG_T6_OPTIONS, LONG, longs(0))
        entries += Entry(TAG_RESOLUTION_UNIT, SHORT, shorts(RESOLUTION_UNIT_INCH))
        writeDirectory(entries)
        pageCount++
    }

    /**
     * How a reader maps a decoded sample to a shade. Uncompressed and LZW bilevel pages carry the page's own bits, where 1 is
     * white (`BlackIsZero`). A Group 4 page carries runs of colours, not bits, and fax decoders such as libtiff's write a black
     * run as 1 bits whatever the tag says, so the page must say `WhiteIsZero` or every such reader shows it inverted.
     */
    private fun photometricOf(page: TiffPage, compression: TiffCompression): Int = when {
        page is TiffRgbPage -> PHOTOMETRIC_RGB
        compression == TiffCompression.CCITT_G4 -> PHOTOMETRIC_WHITE_IS_ZERO
        else -> PHOTOMETRIC_BLACK_IS_ZERO
    }

    /** The picture of [page] in strips, each of them compressed on its own. */
    private fun encodeStrips(page: TiffPage, compression: TiffCompression): List<ByteArray> {
        if (compression == TiffCompression.CCITT_G4) {
            val bilevel = page as TiffBilevelPage
            return listOf(g4.encode(bilevel.bits, bilevel.width, bilevel.height, bilevel.stride))
        }
        val stride = rowBytes(page)
        val rows = rowsPerStrip(page)
        val strips = ArrayList<ByteArray>()
        val raw = rawSamples(page)
        var row = 0
        while (row < page.height) {
            val count = minOf(rows, page.height - row)
            val slice = raw.copyOfRange(row * stride, (row + count) * stride)
            strips += if (compression == TiffCompression.LZW) lzw.encode(slice) else slice
            row += count
        }
        return strips
    }

    private fun rawSamples(page: TiffPage): ByteArray = when (page) {
        is TiffBilevelPage -> page.bits
        is TiffRgbPage -> page.rgb
    }

    private fun rowBytes(page: TiffPage): Int = when (page) {
        is TiffBilevelPage -> page.stride
        is TiffRgbPage -> page.stride
    }

    /** About 32 KiB of uncompressed rows to a strip, and never less than one row. */
    private fun rowsPerStrip(page: TiffPage): Int = maxOf(1, STRIP_BYTES / rowBytes(page))

    /** Writes the directory of the page just written, and points the previous directory at it. */
    private fun writeDirectory(entries: List<Entry>) {
        // Values longer than four bytes live after the directory's own entries, so the directory's size decides where they go.
        alignToWord()
        val directoryStart = sink.position
        val directorySize = 2 + entries.size * ENTRY_SIZE + 4
        var valueStart = directoryStart + directorySize
        val placed = entries.map { entry ->
            if (entry.value.size <= INLINE_VALUE_BYTES) {
                entry to null
            } else {
                val at = valueStart
                valueStart += entry.value.size + (entry.value.size and 1)
                entry to at
            }
        }
        val directory = ByteArray(directorySize)
        writeShort(directory, 0, entries.size)
        for ((index, placement) in placed.withIndex()) {
            val (entry, at) = placement
            val base = 2 + index * ENTRY_SIZE
            writeShort(directory, base, entry.tag)
            writeShort(directory, base + 2, entry.type)
            writeInt(directory, base + 4, entry.count.toLong())
            if (at == null) {
                entry.value.copyInto(directory, base + 8)
            } else {
                writeInt(directory, base + 8, at)
            }
        }
        // The next-directory pointer stays zero until a later page links to this one.
        sink.write(directory)
        for ((entry, at) in placed) {
            if (at != null) {
                check(sink.position == at) { "a value was placed at $at but written at ${sink.position}" }
                sink.write(entry.value)
                if ((entry.value.size and 1) == 1) sink.write(byteArrayOf(0))
            }
        }
        val linkAt = directoryStart + 2 + entries.size * ENTRY_SIZE
        sink.overwrite(nextDirectoryPointer, uint32(directoryStart))
        nextDirectoryPointer = linkAt
    }

    private fun alignToWord() {
        if ((sink.position and 1L) == 1L) sink.write(byteArrayOf(0))
    }

    /** One directory entry: [value] is the entry's data in file byte order, and [count] its number of items. */
    private class Entry(val tag: Int, val type: Int, val value: ByteArray) {
        val count: Int get() = value.size / typeSize(type)
    }

    private companion object {
        /** The ASCII letter I, which marks a file whose numbers are little-endian. */
        const val LITTLE_ENDIAN_MARK: Byte = 0x49
        const val MAGIC = 42
        const val FIRST_DIRECTORY_POINTER = 4L
        const val ENTRY_SIZE = 12
        const val INLINE_VALUE_BYTES = 4
        const val STRIP_BYTES = 32 * 1024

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
        const val TAG_Y_RESOLUTION = 283
        const val TAG_PLANAR_CONFIGURATION = 284
        const val TAG_T6_OPTIONS = 293
        const val TAG_RESOLUTION_UNIT = 296

        const val PHOTOMETRIC_WHITE_IS_ZERO = 0
        const val PHOTOMETRIC_BLACK_IS_ZERO = 1
        const val PHOTOMETRIC_RGB = 2
        const val RESOLUTION_UNIT_INCH = 2

        const val SHORT = 3
        const val LONG = 4
        const val RATIONAL = 5

        fun typeSize(type: Int): Int = when (type) {
            SHORT -> 2
            LONG -> 4
            RATIONAL -> 8
            else -> throw IllegalArgumentException("unknown TIFF type $type")
        }

        fun shorts(vararg values: Int): ByteArray {
            val out = ByteArray(values.size * 2)
            for ((index, value) in values.withIndex()) writeShort(out, index * 2, value)
            return out
        }

        fun longs(vararg values: Long): ByteArray {
            val out = ByteArray(values.size * 4)
            for ((index, value) in values.withIndex()) writeInt(out, index * 4, value)
            return out
        }

        fun rational(numerator: Long, denominator: Long): ByteArray {
            val out = ByteArray(8)
            writeInt(out, 0, numerator)
            writeInt(out, 4, denominator)
            return out
        }

        fun uint32(value: Long): ByteArray = ByteArray(4).also { writeInt(it, 0, value) }

        fun writeShort(target: ByteArray, at: Int, value: Int) {
            target[at] = value.toByte()
            target[at + 1] = (value shr 8).toByte()
        }

        fun writeInt(target: ByteArray, at: Int, value: Long) {
            require(value in 0..0xFFFFFFFFL) { "a TIFF offset or count must fit in 32 bits, got $value" }
            for (shift in 0 until 4) target[at + shift] = (value shr (8 * shift)).toByte()
        }
    }
}
