// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * TIFF LZW (TIFF 6.0, section 13), one strip at a time.
 *
 * Codes start at 9 bits. The width grows as soon as the table holds a code that does not fit, which is the "early change" of
 * TIFF: the code after entry 511 is already 10 bits wide. Each strip starts with a Clear code and ends with an End-of-Information
 * code, so a strip can be read on its own. When the table fills, a Clear code resets it.
 *
 * The table is kept between strips and reset with a generation counter, so encoding a page does not allocate a table per strip.
 */
internal class LzwEncoder {
    private val table = StringTable()

    /** The LZW-compressed form of [input], which may be empty. */
    fun encode(input: ByteArray): ByteArray {
        val out = BitWriter(input.size / 2 + 16)
        table.reset()
        var width = MIN_WIDTH
        var next = FIRST_CODE
        out.write(CLEAR_CODE, width)
        if (input.isEmpty()) {
            out.write(END_CODE, width)
            return out.toByteArray()
        }
        var prefix = input[0].toInt() and BYTE
        for (index in 1 until input.size) {
            val byte = input[index].toInt() and BYTE
            val known = table.find(prefix, byte)
            if (known >= 0) {
                prefix = known
                continue
            }
            out.write(prefix, width)
            table.add(prefix, byte, next)
            next++
            if (next > maxCode(width) && width < MAX_WIDTH) width++
            if (next == TABLE_FULL) {
                out.write(CLEAR_CODE, width)
                table.reset()
                next = FIRST_CODE
                width = MIN_WIDTH
            }
            prefix = byte
        }
        // The last string is written, and the decoder adds its own entry for it before it reads the End code. The
        // encoder has to count that entry too, or the End code would be one bit short of what the decoder expects.
        out.write(prefix, width)
        next++
        if (next > maxCode(width) && width < MAX_WIDTH) width++
        out.write(END_CODE, width)
        return out.toByteArray()
    }

    /** The largest code that fits in [width] bits. */
    private fun maxCode(width: Int): Int = (1 shl width) - 1

    /**
     * The table of strings as (prefix code, byte) to code. Two int arrays of 256 x 4096 entries, one of which holds the
     * generation a slot was written in, so [reset] is a single increment.
     */
    private class StringTable {
        private val codes = IntArray(SLOTS)
        private val generations = IntArray(SLOTS)
        private var generation = 1

        fun reset() {
            generation++
        }

        /** The code for "[prefix] followed by [byte]", or -1 when the table has none. */
        fun find(prefix: Int, byte: Int): Int {
            val slot = prefix * ALPHABET + byte
            return if (generations[slot] == generation) codes[slot] else -1
        }

        fun add(prefix: Int, byte: Int, code: Int) {
            val slot = prefix * ALPHABET + byte
            codes[slot] = code
            generations[slot] = generation
        }

        private companion object {
            const val ALPHABET = 256
            const val SLOTS = 4096 * ALPHABET
        }
    }

    private companion object {
        const val BYTE = 0xFF
        const val CLEAR_CODE = 256
        const val END_CODE = 257
        const val FIRST_CODE = 258
        const val MIN_WIDTH = 9
        const val MAX_WIDTH = 12

        /** When the next code reaches this, the table is cleared. Codes stop at 4095, so there is room to spare. */
        const val TABLE_FULL = 4094
    }
}
