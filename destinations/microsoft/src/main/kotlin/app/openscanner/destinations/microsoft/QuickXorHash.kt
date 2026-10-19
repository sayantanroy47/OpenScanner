// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import java.io.File
import java.util.Base64

/**
 * Microsoft's `quickXorHash` (FR-SND-009, NFR-REL-003): the hash OneDrive and SharePoint report for each file.
 *
 * The algorithm, as Microsoft documents it: a 160-bit buffer; each input byte is XORed into the buffer, its eight bits
 * starting
 * at bit `(11 * index) mod 160` and wrapping around the buffer; after the last byte the file length, eight bytes
 * little-endian, is
 * XORed into the last eight bytes of the buffer. The hash is the buffer's 20 bytes, base64 encoded.
 *
 * It is how an upload recognises a file it already sent (the same size and the same hash at the same path), without a
 * second
 * copy. It cannot tell two different files apart in the rare case of a collision; the size is checked as well.
 */
internal object QuickXorHash {
    private const val WIDTH_BITS = 160
    private const val WIDTH_BYTES = 20
    private const val SHIFT_BITS = 11
    private const val LENGTH_OFFSET = WIDTH_BYTES - 8
    private const val BUFFER_BYTES = 64 * 1024

    /** The hash of [bytes], base64 encoded as Microsoft reports it. */
    fun of(bytes: ByteArray): String {
        val hasher = Hasher()
        bytes.forEach(hasher::update)
        return hasher.base64()
    }

    /** The hash of [file], read once through a buffer, so a large scan is never held in memory. */
    fun of(file: File): String {
        val hasher = Hasher()
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                for (index in 0 until read) hasher.update(buffer[index])
            }
        }
        return hasher.base64()
    }

    /** The running hash: bytes go in one at a time, so a stream of any length is hashed the same way. */
    class Hasher {
        private val cells = ByteArray(WIDTH_BYTES)
        private var length = 0L

        fun update(byte: Byte) {
            val start = ((length % WIDTH_BITS) * SHIFT_BITS % WIDTH_BITS).toInt()
            val value = byte.toInt() and 0xFF
            for (bit in 0 until 8) {
                if (((value shr bit) and 1) == 1) {
                    val index = (start + bit) % WIDTH_BITS
                    cells[index / 8] = (cells[index / 8].toInt() xor (1 shl (index % 8))).toByte()
                }
            }
            length++
        }

        /** The hash of everything given so far, without changing the hasher. */
        fun base64(): String {
            val out = cells.copyOf()
            for (k in 0 until 8) {
                val lengthByte = ((length ushr (8 * k)) and 0xFF).toInt()
                out[LENGTH_OFFSET + k] = (out[LENGTH_OFFSET + k].toInt() xor lengthByte).toByte()
            }
            return Base64.getEncoder().encodeToString(out)
        }
    }
}
