// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

/**
 * Packs variable-width codes into bytes, most significant bit first, which is the TIFF `FillOrder` 1 that every reader expects.
 * The last byte is padded with zero bits.
 */
internal class BitWriter(initialCapacity: Int) {
    private var buffer = ByteArray(maxOf(16, initialCapacity))
    private var length = 0
    private var accumulator = 0L
    private var pending = 0

    /** Appends the low [bits] bits of [value]. [bits] must be between 1 and 24. */
    fun write(value: Int, bits: Int) {
        require(bits in 1..MAX_BITS) { "a code is 1 to $MAX_BITS bits, got $bits" }
        val mask = (1L shl bits) - 1
        accumulator = (accumulator shl bits) or (value.toLong() and mask)
        pending += bits
        while (pending >= 8) {
            pending -= 8
            append(((accumulator ushr pending) and 0xFF).toInt())
        }
        accumulator = accumulator and ((1L shl pending) - 1)
    }

    /** Everything written, with the final partial byte padded by zeros. */
    fun toByteArray(): ByteArray {
        if (pending > 0) {
            append(((accumulator shl (8 - pending)) and 0xFF).toInt())
            pending = 0
            accumulator = 0
        }
        return buffer.copyOf(length)
    }

    private fun append(byte: Int) {
        if (length == buffer.size) buffer = buffer.copyOf(buffer.size * 2)
        buffer[length++] = byte.toByte()
    }

    private companion object {
        const val MAX_BITS = 24
    }
}
